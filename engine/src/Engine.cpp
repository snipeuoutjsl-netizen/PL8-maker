#include "pl8/Engine.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace pl8 {

// ---------------------------------------------------------------------------
// Immutable snapshots handed to the audio thread
// ---------------------------------------------------------------------------

struct GraphClip {
    const SampleBuffer* sample;
    int64_t start;  // in engine samples
    float gain;
};

struct GraphNode {
    int id;
    int parent;  // index into nodes, -1 for master
    ChannelParams* params;
    std::vector<GraphClip> clips;
};

struct RenderGraph {
    std::vector<GraphNode> nodes;  // parents before children
    std::vector<std::shared_ptr<ChannelParams>> paramsKeepAlive;
    std::vector<std::shared_ptr<const SampleBuffer>> samplesKeepAlive;
    std::vector<float> buffers;      // per node: L block then R block
    std::vector<uint8_t> soloChain;  // per node scratch
    double samplesPerBeat = 0.0;
    bool loop = false;
    int64_t loopStart = 0;
    int64_t loopEnd = 0;
    int64_t songEnd = 0;  // end of the last clip

    float* left(size_t i) { return &buffers[i * 2 * kMaxBlockFrames]; }
    float* right(size_t i) { return &buffers[i * 2 * kMaxBlockFrames + kMaxBlockFrames]; }
};

struct PreviewState {
    std::shared_ptr<const SampleBuffer> sample;  // null = stop
};

namespace {

void renderBlock(RenderGraph& g, int64_t pos, int frames, float* out, bool live) {
    const size_t n = g.nodes.size();
    if (n == 0) {
        std::memset(out, 0, sizeof(float) * frames * 2);
        return;
    }
    for (size_t i = 0; i < n; ++i) {
        std::memset(g.left(i), 0, sizeof(float) * frames);
        std::memset(g.right(i), 0, sizeof(float) * frames);
    }

    // Solo: a channel's own clips sound if nothing is soloed, or if it or one
    // of its parents is soloed. Groups always pass their children through, so
    // soloing "Kick" keeps Drums and Master open.
    bool anySolo = false;
    for (size_t i = 0; i < n; ++i) {
        const bool s = g.nodes[i].params->solo.load(std::memory_order_relaxed);
        anySolo |= s;
        const int p = g.nodes[i].parent;
        g.soloChain[i] = s || (p >= 0 && g.soloChain[p]);
    }

    const int64_t blockEnd = pos + frames;
    for (size_t ri = n; ri-- > 0;) {
        GraphNode& node = g.nodes[ri];
        float* L = g.left(ri);
        float* R = g.right(ri);

        if (!anySolo || g.soloChain[ri]) {
            for (const GraphClip& c : node.clips) {
                const SampleBuffer* s = c.sample;
                const int64_t clipEnd = c.start + s->frames;
                if (clipEnd <= pos || c.start >= blockEnd) continue;
                const int64_t from = std::max(pos, c.start);
                const int64_t to = std::min(blockEnd, clipEnd);
                const float* src = s->data.data();
                if (s->channels == 1) {
                    for (int64_t t = from; t < to; ++t) {
                        const float v = src[t - c.start] * c.gain;
                        L[t - pos] += v;
                        R[t - pos] += v;
                    }
                } else {
                    for (int64_t t = from; t < to; ++t) {
                        const int64_t si = (t - c.start) * 2;
                        L[t - pos] += src[si] * c.gain;
                        R[t - pos] += src[si + 1] * c.gain;
                    }
                }
            }
        }

        ChannelParams& p = *node.params;
        const bool muted = p.mute.load(std::memory_order_relaxed);
        const float gain = muted ? 0.0f : p.gain.load(std::memory_order_relaxed);
        const float pan = std::clamp(p.pan.load(std::memory_order_relaxed), -1.0f, 1.0f);
        // Balance law: centre is unity, turning right turns the left side down.
        const float targetL = gain * std::min(1.0f, 1.0f - pan);
        const float targetR = gain * std::min(1.0f, 1.0f + pan);

        float peakL = 0.0f, peakR = 0.0f;
        if (live) {
            if (!p.smoothInit) {
                p.smoothL = targetL;
                p.smoothR = targetR;
                p.smoothInit = true;
            }
            const float stepL = (targetL - p.smoothL) / frames;
            const float stepR = (targetR - p.smoothR) / frames;
            float gl = p.smoothL, gr = p.smoothR;
            for (int f = 0; f < frames; ++f) {
                gl += stepL;
                gr += stepR;
                L[f] *= gl;
                R[f] *= gr;
                peakL = std::max(peakL, std::abs(L[f]));
                peakR = std::max(peakR, std::abs(R[f]));
            }
            p.smoothL = targetL;
            p.smoothR = targetR;
            if (peakL > p.peakL.load(std::memory_order_relaxed)) p.peakL.store(peakL, std::memory_order_relaxed);
            if (peakR > p.peakR.load(std::memory_order_relaxed)) p.peakR.store(peakR, std::memory_order_relaxed);
        } else {
            for (int f = 0; f < frames; ++f) {
                L[f] *= targetL;
                R[f] *= targetR;
            }
        }

        if (node.parent >= 0) {
            float* PL = g.left(node.parent);
            float* PR = g.right(node.parent);
            for (int f = 0; f < frames; ++f) {
                PL[f] += L[f];
                PR[f] += R[f];
            }
        } else {
            for (int f = 0; f < frames; ++f) {
                out[2 * f] = L[f];
                out[2 * f + 1] = R[f];
            }
        }
    }
}

}  // namespace

// ---------------------------------------------------------------------------
// Engine
// ---------------------------------------------------------------------------

Engine::Engine() {
    setChannels({0}, {-1});  // just the master until the app sends its layout
}

Engine::~Engine() = default;

void Engine::loadSample(int sampleId, const float* in, int64_t frames, int channels, int sampleRate) {
    if (channels < 1 || frames < 0 || sampleRate <= 0) return;
    // Fold anything wider than stereo down to two channels.
    std::vector<float> folded;
    const float* src = in;
    int ch = channels;
    if (channels > 2) {
        folded.resize(static_cast<size_t>(frames) * 2);
        for (int64_t f = 0; f < frames; ++f) {
            float l = 0, r = 0;
            for (int c = 0; c < channels; ++c) {
                (c % 2 == 0 ? l : r) += in[f * channels + c];
            }
            const float norm = 2.0f / channels;
            folded[f * 2] = l * norm;
            folded[f * 2 + 1] = r * norm;
        }
        src = folded.data();
        ch = 2;
    }
    // Resample outside the lock: it is the slow part.
    auto buf = std::make_shared<SampleBuffer>();
    buf->channels = ch;
    buf->data = resample(src, frames, ch, sampleRate, kEngineSampleRate, &buf->frames);
    std::lock_guard<std::mutex> lock(mu_);
    samples_[sampleId] = std::move(buf);
    rebuild();
}

void Engine::removeSample(int sampleId) {
    std::lock_guard<std::mutex> lock(mu_);
    samples_.erase(sampleId);
    rebuild();
}

double Engine::sampleLengthSeconds(int sampleId) const {
    std::lock_guard<std::mutex> lock(mu_);
    auto it = samples_.find(sampleId);
    return it == samples_.end() ? 0.0 : static_cast<double>(it->second->frames) / kEngineSampleRate;
}

std::shared_ptr<ChannelParams> Engine::paramsFor(int channelId) {
    auto& p = params_[channelId];
    if (!p) p = std::make_shared<ChannelParams>();
    return p;
}

void Engine::setChannels(const std::vector<int>& ids, const std::vector<int>& parents) {
    std::lock_guard<std::mutex> lock(mu_);
    channelIds_ = ids;
    channelParents_ = parents;
    for (int id : ids) paramsFor(id);
    // Forget parameters of deleted channels (the graph keeps its own refs).
    for (auto it = params_.begin(); it != params_.end();) {
        if (std::find(ids.begin(), ids.end(), it->first) == ids.end()) {
            it = params_.erase(it);
        } else {
            ++it;
        }
    }
    rebuild();
}

void Engine::setClips(const std::vector<ClipSpec>& clips) {
    std::lock_guard<std::mutex> lock(mu_);
    clips_ = clips;
    rebuild();
}

void Engine::setTempo(double bpm) {
    std::lock_guard<std::mutex> lock(mu_);
    bpm_ = std::clamp(bpm, 20.0, 999.0);
    rebuild();
}

void Engine::setLoop(bool enabled, double startBeat, double endBeat) {
    std::lock_guard<std::mutex> lock(mu_);
    loopEnabled_ = enabled && endBeat > startBeat;
    loopStart_ = std::max(0.0, startBeat);
    loopEnd_ = std::max(loopStart_, endBeat);
    rebuild();
}

void Engine::setChannelParams(int channelId, float gainLinear, float pan, bool mute, bool solo) {
    std::lock_guard<std::mutex> lock(mu_);
    auto it = params_.find(channelId);
    if (it == params_.end()) return;
    ChannelParams& p = *it->second;
    p.gain.store(std::max(0.0f, gainLinear));
    p.pan.store(std::clamp(pan, -1.0f, 1.0f));
    p.mute.store(mute);
    p.solo.store(solo);
}

void Engine::readPeak(int channelId, float* left, float* right) {
    std::lock_guard<std::mutex> lock(mu_);
    auto it = params_.find(channelId);
    if (it == params_.end()) {
        *left = *right = 0.0f;
        return;
    }
    *left = it->second->peakL.exchange(0.0f);
    *right = it->second->peakR.exchange(0.0f);
}

RenderGraph* Engine::buildGraph() const {
    auto* g = new RenderGraph();
    g->samplesPerBeat = kEngineSampleRate * 60.0 / bpm_;
    g->loop = loopEnabled_;
    g->loopStart = static_cast<int64_t>(std::llround(loopStart_ * g->samplesPerBeat));
    g->loopEnd = static_cast<int64_t>(std::llround(loopEnd_ * g->samplesPerBeat));

    std::map<int, int> indexOf;
    for (size_t i = 0; i < channelIds_.size(); ++i) {
        const int id = channelIds_[i];
        const int parentId = channelParents_[i];
        int parentIndex = -1;
        if (parentId >= 0) {
            auto pit = indexOf.find(parentId);
            if (pit == indexOf.end()) continue;  // orphan: parent missing or listed later
            parentIndex = pit->second;
        } else if (!g->nodes.empty()) {
            continue;  // only one root (the master)
        }
        auto pit = params_.find(id);
        if (pit == params_.end()) continue;
        indexOf[id] = static_cast<int>(g->nodes.size());
        g->paramsKeepAlive.push_back(pit->second);
        g->nodes.push_back(GraphNode{id, parentIndex, pit->second.get(), {}});
    }

    for (const ClipSpec& c : clips_) {
        auto nit = indexOf.find(c.channelId);
        auto sit = samples_.find(c.sampleId);
        if (nit == indexOf.end() || sit == samples_.end()) continue;
        const int64_t start = static_cast<int64_t>(std::llround(std::max(0.0, c.startBeat) * g->samplesPerBeat));
        g->nodes[nit->second].clips.push_back(GraphClip{sit->second.get(), start, c.gain});
        g->samplesKeepAlive.push_back(sit->second);
        g->songEnd = std::max(g->songEnd, start + sit->second->frames);
    }

    g->buffers.assign(g->nodes.size() * 2 * kMaxBlockFrames, 0.0f);
    g->soloChain.assign(g->nodes.size(), 0);
    return g;
}

void Engine::rebuild() {
    graphBox_.publish(buildGraph());
    previewBox_.collect();
}

double Engine::songLengthBeats() const {
    std::lock_guard<std::mutex> lock(mu_);
    const double spb = kEngineSampleRate * 60.0 / bpm_;
    double end = 0.0;
    for (const ClipSpec& c : clips_) {
        auto sit = samples_.find(c.sampleId);
        if (sit == samples_.end()) continue;
        end = std::max(end, std::max(0.0, c.startBeat) + sit->second->frames / spb);
    }
    return end;
}

// ---- Transport ----

void Engine::play() { playing_.store(true); }

void Engine::stop() { playing_.store(false); }

void Engine::setPositionBeats(double beat) { seekRequestBeats_.store(std::max(0.0, beat)); }

double Engine::positionBeats() const {
    const double seek = seekRequestBeats_.load();
    if (seek >= 0.0) return seek;
    const double spb = samplesPerBeat_.load();
    return spb > 0.0 ? positionSamples_.load() / spb : 0.0;
}

void Engine::preview(int sampleId) {
    std::lock_guard<std::mutex> lock(mu_);
    auto* p = new PreviewState();
    auto it = samples_.find(sampleId);
    if (it != samples_.end()) p->sample = it->second;
    previewBox_.publish(p);
}

void Engine::stopPreview() {
    std::lock_guard<std::mutex> lock(mu_);
    previewBox_.publish(new PreviewState());
}

// ---- Audio thread ----

void Engine::process(float* out, int frames) {
    bool graphChanged = false;
    RenderGraph* g = graphBox_.acquire(&graphChanged);
    double pos = positionSamples_.load(std::memory_order_relaxed);

    if (g != nullptr && graphChanged) {
        // Keep the musical position when the tempo changes.
        const double oldSpb = samplesPerBeat_.load(std::memory_order_relaxed);
        if (oldSpb > 0.0 && oldSpb != g->samplesPerBeat) pos = pos * g->samplesPerBeat / oldSpb;
        samplesPerBeat_.store(g->samplesPerBeat, std::memory_order_relaxed);
    }
    const double seek = seekRequestBeats_.load(std::memory_order_relaxed);
    if (seek >= 0.0 && g != nullptr) {
        pos = seek * g->samplesPerBeat;
        seekRequestBeats_.store(-1.0, std::memory_order_relaxed);
    }

    int done = 0;
    int64_t ipos = static_cast<int64_t>(pos);
    if (g != nullptr && playing_.load(std::memory_order_relaxed)) {
        while (done < frames) {
            int n = std::min(frames - done, kMaxBlockFrames);
            if (g->loop && ipos < g->loopEnd) n = static_cast<int>(std::min<int64_t>(n, g->loopEnd - ipos));
            renderBlock(*g, ipos, n, out + done * 2, true);
            ipos += n;
            done += n;
            if (g->loop && ipos >= g->loopEnd) ipos = g->loopStart;
        }
        positionSamples_.store(static_cast<double>(ipos), std::memory_order_relaxed);
    } else {
        std::memset(out, 0, sizeof(float) * frames * 2);
        positionSamples_.store(pos, std::memory_order_relaxed);
    }

    // Browser preview plays on top of the mix.
    bool previewChanged = false;
    PreviewState* pv = previewBox_.acquire(&previewChanged);
    if (previewChanged) previewPos_ = 0;
    if (pv != nullptr && pv->sample) {
        const SampleBuffer& s = *pv->sample;
        const float gain = 0.8f;
        for (int f = 0; f < frames && previewPos_ < s.frames; ++f, ++previewPos_) {
            if (s.channels == 1) {
                const float v = s.data[previewPos_] * gain;
                out[2 * f] += v;
                out[2 * f + 1] += v;
            } else {
                out[2 * f] += s.data[previewPos_ * 2] * gain;
                out[2 * f + 1] += s.data[previewPos_ * 2 + 1] * gain;
            }
        }
    }

    // Protect ears and speakers: hard ceiling on the device output.
    for (int i = 0; i < frames * 2; ++i) out[i] = std::clamp(out[i], -1.0f, 1.0f);
}

// ---------------------------------------------------------------------------
// WAV export
// ---------------------------------------------------------------------------

namespace {

void put16(std::vector<uint8_t>& b, uint32_t v) {
    b.push_back(v & 0xff);
    b.push_back((v >> 8) & 0xff);
}
void put32(std::vector<uint8_t>& b, uint32_t v) {
    put16(b, v & 0xffff);
    put16(b, v >> 16);
}
void putTag(std::vector<uint8_t>& b, const char* t) { b.insert(b.end(), t, t + 4); }

std::vector<uint8_t> wavHeader(ExportFormat fmt, int64_t frames) {
    const int bits = static_cast<int>(fmt);
    const int channels = 2;
    const uint32_t blockAlign = channels * bits / 8;
    const uint32_t dataBytes = static_cast<uint32_t>(frames * blockAlign);
    const bool isFloat = fmt == ExportFormat::Float32;
    const uint32_t fmtSize = isFloat ? 18 : 16;
    const uint32_t factSize = isFloat ? 12 : 0;

    std::vector<uint8_t> b;
    putTag(b, "RIFF");
    put32(b, 4 + (8 + fmtSize) + factSize + (8 + dataBytes));
    putTag(b, "WAVE");
    putTag(b, "fmt ");
    put32(b, fmtSize);
    put16(b, isFloat ? 3 : 1);
    put16(b, channels);
    put32(b, kEngineSampleRate);
    put32(b, kEngineSampleRate * blockAlign);
    put16(b, blockAlign);
    put16(b, bits);
    if (isFloat) {
        put16(b, 0);  // cbSize
        putTag(b, "fact");
        put32(b, 4);
        put32(b, static_cast<uint32_t>(frames));
    }
    putTag(b, "data");
    put32(b, dataBytes);
    return b;
}

}  // namespace

bool Engine::exportWav(FILE* file, ExportFormat format, double tailSeconds) {
    exportProgress_.store(0.0f);
    std::unique_ptr<RenderGraph> g;
    {
        // Snapshot the project; rendering then runs without holding the lock,
        // so the app stays responsive during a long export.
        std::lock_guard<std::mutex> lock(mu_);
        g.reset(buildGraph());
    }
    g->loop = false;
    const int64_t total = g->songEnd + static_cast<int64_t>(std::max(0.0, tailSeconds) * kEngineSampleRate);

    const std::vector<uint8_t> header = wavHeader(format, total);
    if (fwrite(header.data(), 1, header.size(), file) != header.size()) return false;

    std::vector<float> block(kMaxBlockFrames * 2);
    std::vector<uint8_t> bytes(kMaxBlockFrames * 2 * 4);
    uint32_t rng = 0x12345678u;
    auto rand01 = [&rng]() {  // uniform in [0, 1)
        rng = rng * 1664525u + 1013904223u;
        return (rng >> 8) * (1.0f / 16777216.0f);
    };

    for (int64_t pos = 0; pos < total; pos += kMaxBlockFrames) {
        const int n = static_cast<int>(std::min<int64_t>(kMaxBlockFrames, total - pos));
        renderBlock(*g, pos, n, block.data(), false);
        size_t len = 0;
        for (int i = 0; i < n * 2; ++i) {
            const float v = block[i];
            switch (format) {
                case ExportFormat::Float32: {
                    std::memcpy(&bytes[len], &v, 4);  // little-endian on all Android ABIs
                    len += 4;
                    break;
                }
                case ExportFormat::Pcm24: {
                    const double c = std::clamp(static_cast<double>(v), -1.0, 1.0);
                    const int32_t s = static_cast<int32_t>(std::lround(c * 8388607.0));
                    bytes[len++] = s & 0xff;
                    bytes[len++] = (s >> 8) & 0xff;
                    bytes[len++] = (s >> 16) & 0xff;
                    break;
                }
                case ExportFormat::Pcm16: {
                    // TPDF dither hides the quantisation distortion of 16-bit.
                    const float d = (rand01() - rand01());
                    const float scaled = std::clamp(v * 32767.0f + d, -32768.0f, 32767.0f);
                    const int16_t s = static_cast<int16_t>(std::lround(scaled));
                    bytes[len++] = s & 0xff;
                    bytes[len++] = (s >> 8) & 0xff;
                    break;
                }
            }
        }
        if (fwrite(bytes.data(), 1, len, file) != len) return false;
        exportProgress_.store(static_cast<float>(pos + n) / static_cast<float>(std::max<int64_t>(1, total)));
    }
    exportProgress_.store(1.0f);
    return fflush(file) == 0;
}

}  // namespace pl8
