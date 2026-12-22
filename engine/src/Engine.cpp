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
    ChannelState* state;
    std::vector<GraphClip> clips;
    ResolvedInstrument instrument;
    std::vector<NoteEvent> notes;  // sorted by start
};

struct RenderGraph {
    std::vector<GraphNode> nodes;  // parents before children
    std::vector<std::shared_ptr<ChannelParams>> paramsKeepAlive;
    std::vector<std::shared_ptr<ChannelState>> statesKeepAlive;
    std::vector<std::shared_ptr<const SampleBuffer>> samplesKeepAlive;
    std::vector<const SampleBuffer*> samplePtrs;  // sorted, for voice checks
    std::vector<float> buffers;      // per node: L block then R block
    std::vector<float> keys;         // per node: its own sound plus its children's, mono, for sidechain
    std::vector<float> scratch = std::vector<float>(2 * kMaxBlockFrames);
    std::vector<uint8_t> soloChain;  // per node scratch
    double samplesPerBeat = 0.0;
    bool loop = false;
    int64_t loopStart = 0;
    int64_t loopEnd = 0;
    int64_t songEnd = 0;  // end of the last clip

    float* left(size_t i) { return &buffers[i * 2 * kMaxBlockFrames]; }
    float* right(size_t i) { return &buffers[i * 2 * kMaxBlockFrames + kMaxBlockFrames]; }
    float* key(size_t i) { return &keys[i * kMaxBlockFrames]; }

    int indexOf(int channelId) const {
        for (size_t i = 0; i < nodes.size(); ++i) {
            if (nodes[i].id == channelId) return static_cast<int>(i);
        }
        return -1;
    }
};

struct PreviewState {
    std::shared_ptr<const SampleBuffer> sample;  // null = stop
};

namespace {

// Renders one block of the whole mix. `playing`: the timeline is running (clips
// and notes are triggered). `live`: the device output, which updates meters.
void renderBlock(RenderGraph& g, int64_t pos, int frames, float* out, bool playing, bool live) {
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

        if (playing) {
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

        // Instrument: start the notes that begin in this block, then render
        // every sounding voice (also when stopped, for live playing and tails).
        if (node.instrument.type != InstrumentType::None) {
            ChannelState& st = *node.state;
            if (playing) {
                auto it = std::lower_bound(node.notes.begin(), node.notes.end(), pos,
                                           [](const NoteEvent& n, int64_t p) { return n.start < p; });
                for (; it != node.notes.end() && it->start < blockEnd; ++it) {
                    noteOn(st, node.instrument, it->pitch, it->velocity, static_cast<int>(it->start - pos), it->end, true);
                }
            }
            renderVoices(st, pos, frames, L, R);
            if (live) node.params->voices.store(activeVoices(st), std::memory_order_relaxed);
        }
    }

    // Sidechain keys: each channel's own sound, plus its children's, before
    // faders, mute and solo. So a muted kick still pumps the bass ("ghost
    // kick"), and soloing the bass still lets you hear the pump.
    for (size_t i = 0; i < n; ++i) {
        float* K = g.key(i);
        const float* L = g.left(i);
        const float* R = g.right(i);
        for (int f = 0; f < frames; ++f) K[f] = 0.5f * (L[f] + R[f]);
    }
    for (size_t ri = n; ri-- > 1;) {
        const int p = g.nodes[ri].parent;
        if (p < 0) continue;
        float* PK = g.key(p);
        const float* K = g.key(ri);
        for (int f = 0; f < frames; ++f) PK[f] += K[f];
    }

    // Solo: a channel that isn't soloed (directly or through a parent) loses
    // its own sound; its children are decided on their own.
    if (anySolo) {
        for (size_t i = 0; i < n; ++i) {
            if (g.soloChain[i]) continue;
            std::memset(g.left(i), 0, sizeof(float) * frames);
            std::memset(g.right(i), 0, sizeof(float) * frames);
        }
    }

    // Now mix bottom-up: sidechain, fader and pan, then into the parent.
    for (size_t ri = n; ri-- > 0;) {
        GraphNode& node = g.nodes[ri];
        float* L = g.left(ri);
        float* R = g.right(ri);
        ChannelParams& p = *node.params;
        ChannelState& sm = *node.state;

        const int scId = p.scSource.load(std::memory_order_relaxed);
        const float depth = std::clamp(p.scDepth.load(std::memory_order_relaxed), 0.0f, 1.0f);
        const int src = (scId >= 0 && depth > 0.0f) ? g.indexOf(scId) : -1;
        if (src >= 0 && src != static_cast<int>(ri)) {
            // Fast attack so the duck lands with the kick; the release sets the pump.
            const float release = std::clamp(p.scRelease.load(std::memory_order_relaxed), 0.01f, 2.0f);
            const float atk = 1.0f - std::exp(-1.0f / (0.002f * kEngineSampleRate));
            const float rel = 1.0f - std::exp(-1.0f / (release * 0.25f * kEngineSampleRate));
            constexpr float kThreshold = 0.1f;  // about -20 dBFS: anything louder ducks fully
            const float* K = g.key(src);
            float gsc = sm.scGain;
            float lowest = 1.0f;
            for (int f = 0; f < frames; ++f) {
                const float hit = std::min(1.0f, std::abs(K[f]) / kThreshold);
                const float target = 1.0f - depth * hit;
                gsc += (target - gsc) * (target < gsc ? atk : rel);
                L[f] *= gsc;
                R[f] *= gsc;
                lowest = std::min(lowest, gsc);
            }
            sm.scGain = gsc;
            if (live && 1.0f - lowest > p.scDuck.load(std::memory_order_relaxed)) {
                p.scDuck.store(1.0f - lowest, std::memory_order_relaxed);
            }
        } else {
            sm.scGain = 1.0f;
        }

        const bool muted = p.mute.load(std::memory_order_relaxed);
        const float gain = muted ? 0.0f : p.gain.load(std::memory_order_relaxed);
        const float pan = std::clamp(p.pan.load(std::memory_order_relaxed), -1.0f, 1.0f);
        // Balance law: centre is unity, turning right turns the left side down.
        const float targetL = gain * std::min(1.0f, 1.0f - pan);
        const float targetR = gain * std::min(1.0f, 1.0f + pan);

        // Fader moves are ramped over the block so they never click.
        if (!sm.smoothInit) {
            sm.smoothL = targetL;
            sm.smoothR = targetR;
            sm.smoothInit = true;
        }
        const float stepL = (targetL - sm.smoothL) / frames;
        const float stepR = (targetR - sm.smoothR) / frames;
        float gl = sm.smoothL, gr = sm.smoothR;
        float peakL = 0.0f, peakR = 0.0f;
        for (int f = 0; f < frames; ++f) {
            gl += stepL;
            gr += stepR;
            L[f] *= gl;
            R[f] *= gr;
            peakL = std::max(peakL, std::abs(L[f]));
            peakR = std::max(peakR, std::abs(R[f]));
        }
        sm.smoothL = targetL;
        sm.smoothR = targetR;
        if (live) {
            if (peakL > p.peakL.load(std::memory_order_relaxed)) p.peakL.store(peakL, std::memory_order_relaxed);
            if (peakR > p.peakR.load(std::memory_order_relaxed)) p.peakR.store(peakR, std::memory_order_relaxed);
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
    for (int id : ids) {
        paramsFor(id);
        auto& st = states_[id];
        if (!st) st = std::make_shared<ChannelState>();
    }
    // Forget deleted channels (the current graph keeps its own references
    // until the audio thread lets go of it).
    auto gone = [&ids](int id) { return std::find(ids.begin(), ids.end(), id) == ids.end(); };
    for (auto it = params_.begin(); it != params_.end();) it = gone(it->first) ? params_.erase(it) : std::next(it);
    for (auto it = states_.begin(); it != states_.end();) it = gone(it->first) ? states_.erase(it) : std::next(it);
    for (auto it = instruments_.begin(); it != instruments_.end();) {
        it = gone(it->first) ? instruments_.erase(it) : std::next(it);
    }
    rebuild();
}

void Engine::setClips(const std::vector<ClipSpec>& clips) {
    std::lock_guard<std::mutex> lock(mu_);
    clips_ = clips;
    rebuild();
}

void Engine::setNotes(const std::vector<NoteSpec>& notes) {
    std::lock_guard<std::mutex> lock(mu_);
    notes_ = notes;
    rebuild();
}

void Engine::setInstrument(int channelId, const InstrumentSpec& spec) {
    std::lock_guard<std::mutex> lock(mu_);
    if (spec.type == InstrumentType::None) {
        instruments_.erase(channelId);
    } else {
        instruments_[channelId] = spec;
    }
    rebuild();
}

void Engine::liveNote(int channelId, int pitch, float velocity) {
    std::lock_guard<std::mutex> lock(liveMu_);
    liveQueue_.push(LiveNote{channelId, pitch, velocity});
}

int Engine::voiceCount(int channelId) {
    std::lock_guard<std::mutex> lock(mu_);
    auto it = params_.find(channelId);
    return it == params_.end() ? 0 : it->second->voices.load();
}

std::vector<double> Engine::detectSlices(int sampleId, int maxSlices) const {
    std::shared_ptr<const SampleBuffer> s;
    {
        std::lock_guard<std::mutex> lock(mu_);
        auto it = samples_.find(sampleId);
        if (it == samples_.end()) return {0.0};
        s = it->second;
    }
    return detectTransients(*s, maxSlices);
}

double Engine::tailSecondsFor(const InstrumentSpec& spec) const {
    // How long an instrument can keep sounding after a note ends.
    if (spec.type == InstrumentType::Sampler) {
        double t = spec.sampler.release;
        if (spec.sampler.oneShot || !spec.sampler.slices.empty()) {
            auto it = samples_.find(spec.sampler.sampleId);
            if (it != samples_.end()) t = std::max(t, static_cast<double>(it->second->frames) / kEngineSampleRate * 4);
        }
        return t;
    }
    if (spec.type == InstrumentType::DrumRack) {
        double t = 0.0;
        for (const DrumPadSpec& p : spec.pads) {
            auto it = samples_.find(p.sampleId);
            if (it == samples_.end()) continue;
            const double ratio = std::pow(2.0, p.tune / 12.0);
            t = std::max(t, static_cast<double>(it->second->frames) / kEngineSampleRate / ratio);
        }
        return t;
    }
    return 0.0;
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

void Engine::setSidechain(int channelId, int sourceId, float depth, float releaseSeconds) {
    std::lock_guard<std::mutex> lock(mu_);
    auto it = params_.find(channelId);
    if (it == params_.end()) return;
    ChannelParams& p = *it->second;
    p.scDepth.store(std::clamp(depth, 0.0f, 1.0f));
    p.scRelease.store(std::clamp(releaseSeconds, 0.01f, 2.0f));
    p.scSource.store(sourceId == channelId ? -1 : sourceId);
}

float Engine::readDuck(int channelId) {
    std::lock_guard<std::mutex> lock(mu_);
    auto it = params_.find(channelId);
    return it == params_.end() ? 0.0f : it->second->scDuck.exchange(0.0f);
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

RenderGraph* Engine::buildGraph(bool forExport) const {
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
        auto sit = states_.find(id);
        if (pit == params_.end() || sit == states_.end()) continue;
        // An export renders with fresh voices so it never disturbs playback.
        std::shared_ptr<ChannelState> state = forExport ? std::make_shared<ChannelState>() : sit->second;
        indexOf[id] = static_cast<int>(g->nodes.size());
        g->paramsKeepAlive.push_back(pit->second);
        g->statesKeepAlive.push_back(state);
        GraphNode node{id, parentIndex, pit->second.get(), state.get(), {}, {}, {}};

        auto iit = instruments_.find(id);
        if (iit != instruments_.end()) {
            const InstrumentSpec& spec = iit->second;
            ResolvedInstrument& r = node.instrument;
            r.type = spec.type;
            auto sample = [&](int sampleId) -> const SampleBuffer* {
                auto it = samples_.find(sampleId);
                if (it == samples_.end()) return nullptr;
                g->samplesKeepAlive.push_back(it->second);
                return it->second.get();
            };
            if (spec.type == InstrumentType::Sampler) {
                const SamplerSpec& sp = spec.sampler;
                r.sample = sample(sp.sampleId);
                r.rootNote = sp.rootNote;
                r.pitchOffset = sp.transpose + sp.fineCents / 100.0;
                r.gain = sp.gain;
                r.attack = sp.attack;
                r.decay = sp.decay;
                r.sustain = sp.sustain;
                r.release = sp.release;
                r.oneShot = sp.oneShot;
                r.mono = sp.mono;
                r.glide = sp.glide;
                if (r.sample) {
                    const int64_t n = r.sample->frames;
                    r.startFrame = std::clamp<int64_t>(static_cast<int64_t>(sp.start * n), 0, n);
                    r.endFrame = std::clamp<int64_t>(static_cast<int64_t>(sp.end * n), r.startFrame, n);
                    for (double sl : sp.slices) {
                        r.sliceStarts.push_back(std::clamp<int64_t>(static_cast<int64_t>(sl * n), 0, n));
                    }
                    std::sort(r.sliceStarts.begin(), r.sliceStarts.end());
                }
            } else if (spec.type == InstrumentType::DrumRack) {
                for (int i = 0; i < kDrumPads; ++i) {
                    const DrumPadSpec& ps = spec.pads[i];
                    ResolvedPad& rp = r.pads[i];
                    rp.sample = sample(ps.sampleId);
                    const float pan = std::clamp(ps.pan, -1.0f, 1.0f);
                    rp.gainL = ps.gain * std::min(1.0f, 1.0f - pan);
                    rp.gainR = ps.gain * std::min(1.0f, 1.0f + pan);
                    rp.ratio = std::pow(2.0, ps.tune / 12.0);
                    rp.choke = ps.choke;
                }
            }
        }
        g->nodes.push_back(std::move(node));
    }

    for (const NoteSpec& ns : notes_) {
        auto nit = indexOf.find(ns.channelId);
        if (nit == indexOf.end()) continue;
        GraphNode& node = g->nodes[nit->second];
        if (node.instrument.type == InstrumentType::None) continue;
        const int64_t start = static_cast<int64_t>(std::llround(std::max(0.0, ns.startBeat) * g->samplesPerBeat));
        const int64_t end = start + std::max<int64_t>(1, static_cast<int64_t>(std::llround(ns.lengthBeats * g->samplesPerBeat)));
        node.notes.push_back(NoteEvent{start, end, std::clamp(ns.pitch, 0, 127), std::clamp(ns.velocity, 0.0f, 1.0f)});
        const double tail = tailSecondsFor(instruments_.at(ns.channelId));
        g->songEnd = std::max(g->songEnd, end + static_cast<int64_t>(tail * kEngineSampleRate));
    }
    for (GraphNode& node : g->nodes) {
        std::stable_sort(node.notes.begin(), node.notes.end(),
                         [](const NoteEvent& a, const NoteEvent& b) { return a.start < b.start; });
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

    for (const auto& sp : g->samplesKeepAlive) g->samplePtrs.push_back(sp.get());
    std::sort(g->samplePtrs.begin(), g->samplePtrs.end());
    g->samplePtrs.erase(std::unique(g->samplePtrs.begin(), g->samplePtrs.end()), g->samplePtrs.end());

    g->buffers.assign(g->nodes.size() * 2 * kMaxBlockFrames, 0.0f);
    g->soloChain.assign(g->nodes.size(), 0);
    g->keys.assign(g->nodes.size() * kMaxBlockFrames, 0.0f);
    return g;
}

void Engine::rebuild() {
    graphBox_.publish(buildGraph(false));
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
    for (const NoteSpec& n : notes_) end = std::max(end, n.startBeat + n.lengthBeats);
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

    if (g == nullptr) {
        std::memset(out, 0, sizeof(float) * frames * 2);
        return;
    }
    auto releaseAll = [g](bool fast) {
        for (GraphNode& n : g->nodes) releaseSequenced(*n.state, fast);
    };
    if (graphChanged) {
        // Voices must not outlive the samples they play.
        for (GraphNode& n : g->nodes) dropVoicesNotIn(*n.state, g->samplePtrs);
    }

    // Notes played live (keys, pads, MIDI keyboard).
    LiveNote ev;
    while (liveQueue_.pop(ev)) {
        const int idx = g->indexOf(ev.channelId);
        if (idx < 0) continue;
        GraphNode& n = g->nodes[idx];
        if (ev.velocity > 0.0f) {
            noteOn(*n.state, n.instrument, ev.pitch, ev.velocity, 0, kNever, false);
        } else {
            noteOff(*n.state, n.instrument, ev.pitch);
        }
    }

    const bool playing = playing_.load(std::memory_order_relaxed);
    int64_t ipos = static_cast<int64_t>(pos);
    if (wasPlaying_ && !playing) releaseAll(false);                 // stopped: let notes ring out
    if (wasPlaying_ && playing && ipos != expectedPos_) releaseAll(true);  // jumped

    // Stopped with nothing sounding: output silence without mixing every
    // channel, so an idle app costs next to no battery.
    bool silent = !playing;
    if (silent) {
        for (const GraphNode& n : g->nodes) {
            if (n.instrument.type != InstrumentType::None && activeVoices(*n.state) > 0) {
                silent = false;
                break;
            }
        }
    }
    if (silent) {
        std::memset(out, 0, sizeof(float) * frames * 2);
        for (GraphNode& n : g->nodes) {
            n.state->scGain = 1.0f;
            n.params->voices.store(0, std::memory_order_relaxed);
        }
    }

    int done = silent ? frames : 0;
    while (done < frames) {
        int n = std::min(frames - done, kMaxBlockFrames);
        if (playing && g->loop && ipos < g->loopEnd) n = static_cast<int>(std::min<int64_t>(n, g->loopEnd - ipos));
        renderBlock(*g, ipos, n, out + done * 2, playing, true);
        done += n;
        if (playing) {
            ipos += n;
            if (g->loop && ipos >= g->loopEnd) {
                ipos = g->loopStart;
                releaseAll(true);
            }
        }
    }
    positionSamples_.store(playing ? static_cast<double>(ipos) : pos, std::memory_order_relaxed);
    expectedPos_ = ipos;
    wasPlaying_ = playing;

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
        g.reset(buildGraph(true));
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
        renderBlock(*g, pos, n, block.data(), true, false);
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
