#include "pl8/Instruments.h"

#include <algorithm>
#include <cmath>

#include "pl8/Engine.h"

namespace pl8 {
namespace {

constexpr float kKillSamples = 96.0f;  // ~2 ms fade when a voice is cut off

float velocityGain(float v) {
    v = std::clamp(v, 0.0f, 1.0f);
    return v * std::sqrt(v);  // gentle curve: soft hits are quieter, as on hardware
}

Voice& allocate(ChannelState& st) {
    for (Voice& v : st.voices) {
        if (!v.active) return v;
    }
    // Steal: prefer the oldest releasing voice, else the oldest.
    Voice* best = nullptr;
    for (Voice& v : st.voices) {
        if (v.stage == Voice::Release && (!best || v.age < best->age)) best = &v;
    }
    if (!best) {
        for (Voice& v : st.voices) {
            if (!best || v.age < best->age) best = &v;
        }
    }
    return *best;
}

void startRelease(Voice& v, float samples) {
    if (v.stage == Voice::Off) return;
    v.stage = Voice::Release;
    v.releaseSamples = std::max(1.0f, samples);
    v.releaseStep = v.env / v.releaseSamples;
}

void setEnvelope(Voice& v, float attack, float decay, float sustain, float release) {
    const float sr = static_cast<float>(kEngineSampleRate);
    v.sustain = std::clamp(sustain, 0.0f, 1.0f);
    v.releaseSamples = std::max(1.0f, release * sr);
    if (attack > 0.0f) {
        v.env = 0.0f;
        v.stage = Voice::Attack;
        v.attackStep = 1.0f / (attack * sr);
    } else {
        v.env = 1.0f;
        v.stage = Voice::Decay;
    }
    v.decayStep = decay > 0.0f ? (1.0f - v.sustain) / (decay * sr) : 1.0f;
}

// 4-point Hermite interpolation: smooth pitch shifting without the dullness
// of linear interpolation.
inline float hermite(float xm1, float x0, float x1, float x2, float t) {
    const float c1 = 0.5f * (x1 - xm1);
    const float c2 = xm1 - 2.5f * x0 + 2.0f * x1 - 0.5f * x2;
    const float c3 = 0.5f * (x2 - xm1) + 1.5f * (x0 - x1);
    return ((c3 * t + c2) * t + c1) * t + x0;
}

inline float at(const SampleBuffer& s, int64_t i, int ch) {
    i = std::clamp<int64_t>(i, 0, s.frames - 1);
    return s.data[static_cast<size_t>(i * s.channels + ch)];
}

}  // namespace

void noteOn(ChannelState& st, const ResolvedInstrument& inst, int note, float velocity, int delay,
            int64_t releaseAt, bool sequenced) {
    const float vel = velocityGain(velocity);

    if (inst.type == InstrumentType::DrumRack) {
        const int pad = note - kDrumBaseNote;
        if (pad < 0 || pad >= kDrumPads) return;
        const ResolvedPad& p = inst.pads[pad];
        if (p.sample == nullptr || p.sample->frames == 0) return;
        if (p.choke > 0) {
            for (Voice& v : st.voices) {
                if (v.active && v.choke == p.choke && v.pad != pad) startRelease(v, kKillSamples);
            }
        }
        Voice& v = allocate(st);
        v = Voice();
        v.active = true;
        v.sequenced = sequenced;
        v.oneShot = true;
        v.note = note;
        v.pad = pad;
        v.choke = p.choke;
        v.age = ++st.clock;
        v.sample = p.sample;
        v.inc = p.ratio;
        v.endFrame = p.sample->frames;
        v.gainL = p.gainL * vel;
        v.gainR = p.gainR * vel;
        v.delay = delay;
        v.releaseAt = kNever;
        v.env = 1.0f;
        v.stage = Voice::Sustain;
        v.sustain = 1.0f;
        return;
    }

    if (inst.type != InstrumentType::Sampler || inst.sample == nullptr || inst.sample->frames == 0) return;

    int64_t start = inst.startFrame;
    int64_t end = inst.endFrame;
    double semis;
    if (!inst.sliceStarts.empty()) {
        const int idx = note - kSliceBaseNote;
        if (idx < 0 || idx >= static_cast<int>(inst.sliceStarts.size())) return;
        start = inst.sliceStarts[idx];
        end = idx + 1 < static_cast<int>(inst.sliceStarts.size()) ? inst.sliceStarts[idx + 1] : inst.endFrame;
        semis = inst.pitchOffset;
    } else {
        semis = (note - inst.rootNote) + inst.pitchOffset;
    }
    if (end <= start) return;
    const double inc = std::pow(2.0, semis / 12.0);

    if (inst.mono) {
        // One voice: a new note while another is held glides to it (or jumps
        // straight there with no glide) without restarting the sound.
        for (Voice& v : st.voices) {
            if (v.active && v.stage != Voice::Release && v.stage != Voice::Off && v.sample == inst.sample) {
                const int glideSamples = static_cast<int>(inst.glide * kEngineSampleRate);
                if (glideSamples > 0) {
                    v.glideLeft = glideSamples;
                    v.glideMul = std::pow(inc / v.inc, 1.0 / glideSamples);
                } else {
                    v.inc = inc;
                    v.glideLeft = 0;
                }
                v.note = note;
                v.sequenced = sequenced;
                v.releaseAt = releaseAt;
                v.gainL = v.gainR = inst.gain * vel;
                v.age = ++st.clock;
                return;
            }
        }
        for (Voice& v : st.voices) {
            if (v.active) startRelease(v, kKillSamples);
        }
    }

    Voice& v = allocate(st);
    v = Voice();
    v.active = true;
    v.sequenced = sequenced;
    v.oneShot = inst.oneShot;
    v.note = note;
    v.age = ++st.clock;
    v.sample = inst.sample;
    v.pos = static_cast<double>(start);
    v.inc = inc;
    v.endFrame = end;
    v.gainL = v.gainR = inst.gain * vel;
    v.delay = delay;
    v.releaseAt = releaseAt;
    setEnvelope(v, inst.attack, inst.decay, inst.sustain, inst.release);
}

void noteOff(ChannelState& st, const ResolvedInstrument& inst, int note) {
    for (Voice& v : st.voices) {
        if (v.active && !v.sequenced && v.note == note && !v.oneShot && v.stage != Voice::Release) {
            startRelease(v, v.releaseSamples);
        }
    }
    (void)inst;
}

void releaseSequenced(ChannelState& st, bool fast) {
    for (Voice& v : st.voices) {
        if (!v.active || !v.sequenced) continue;
        if (v.delay > 0) {
            v.active = false;  // never started
            continue;
        }
        startRelease(v, fast ? kKillSamples : v.releaseSamples);
    }
}

void killAll(ChannelState& st) {
    for (Voice& v : st.voices) v.active = false;
}

void dropVoicesNotIn(ChannelState& st, const std::vector<const SampleBuffer*>& live) {
    for (Voice& v : st.voices) {
        if (v.active && !std::binary_search(live.begin(), live.end(), v.sample)) v.active = false;
    }
}

int activeVoices(const ChannelState& st) {
    int n = 0;
    for (const Voice& v : st.voices) n += v.active ? 1 : 0;
    return n;
}

void renderVoices(ChannelState& st, int64_t pos, int frames, float* L, float* R) {
    for (Voice& v : st.voices) {
        if (!v.active) continue;
        const SampleBuffer& s = *v.sample;
        const bool stereo = s.channels == 2;
        for (int f = 0; f < frames; ++f) {
            if (v.delay > 0) {
                --v.delay;
                continue;
            }
            if (!v.oneShot && v.stage < Voice::Release && pos + f >= v.releaseAt) {
                startRelease(v, v.releaseSamples);
            }
            switch (v.stage) {
                case Voice::Attack:
                    v.env += v.attackStep;
                    if (v.env >= 1.0f) {
                        v.env = 1.0f;
                        v.stage = Voice::Decay;
                    }
                    break;
                case Voice::Decay:
                    v.env -= v.decayStep;
                    if (v.env <= v.sustain) {
                        v.env = v.sustain;
                        v.stage = Voice::Sustain;
                    }
                    break;
                case Voice::Sustain:
                    break;
                case Voice::Release:
                    v.env -= v.releaseStep;
                    if (v.env <= 0.0f) {
                        v.env = 0.0f;
                        v.stage = Voice::Off;
                    }
                    break;
                case Voice::Off:
                    break;
            }
            if (v.stage == Voice::Off || (v.stage == Voice::Sustain && v.sustain <= 0.0f)) {
                v.active = false;
                break;
            }

            const int64_t i = static_cast<int64_t>(v.pos);
            const float t = static_cast<float>(v.pos - static_cast<double>(i));
            float l, r;
            if (v.inc == 1.0 && t == 0.0f) {
                l = at(s, i, 0);
                r = stereo ? at(s, i, 1) : l;
            } else {
                l = hermite(at(s, i - 1, 0), at(s, i, 0), at(s, i + 1, 0), at(s, i + 2, 0), t);
                r = stereo ? hermite(at(s, i - 1, 1), at(s, i, 1), at(s, i + 1, 1), at(s, i + 2, 1), t) : l;
            }
            L[f] += l * v.env * v.gainL;
            R[f] += r * v.env * v.gainR;

            v.pos += v.inc;
            if (v.glideLeft > 0) {
                v.inc *= v.glideMul;
                --v.glideLeft;
            }
            if (v.pos >= static_cast<double>(v.endFrame)) {
                v.active = false;
                break;
            }
        }
    }
}

std::vector<double> detectTransients(const SampleBuffer& s, int maxSlices) {
    std::vector<double> out{0.0};
    if (s.frames < 2048 || maxSlices <= 1) return out;
    constexpr int hop = 256;
    const int64_t hops = s.frames / hop;
    std::vector<float> energy(static_cast<size_t>(hops), 0.0f);
    for (int64_t h = 0; h < hops; ++h) {
        float e = 0.0f;
        for (int64_t f = h * hop; f < (h + 1) * hop; ++f) {
            for (int c = 0; c < s.channels; ++c) {
                const float x = s.data[static_cast<size_t>(f * s.channels + c)];
                e += x * x;
            }
        }
        energy[h] = std::sqrt(e / (hop * s.channels));
    }
    // Onset strength: how much louder this hop is than the recent past.
    struct Onset {
        int64_t hop;
        float strength;
    };
    std::vector<Onset> onsets;
    const float floorLevel = *std::max_element(energy.begin(), energy.end()) * 0.05f;
    for (int64_t h = 4; h < hops; ++h) {
        float past = 0.0f;
        for (int k = 1; k <= 4; ++k) past = std::max(past, energy[h - k]);
        const float rise = energy[h] - past;
        if (energy[h] > floorLevel && rise > 0.0f && energy[h] > past * 1.6f) onsets.push_back({h, rise});
    }
    // Strongest first, keeping hits at least ~60 ms apart.
    std::sort(onsets.begin(), onsets.end(), [](const Onset& a, const Onset& b) { return a.strength > b.strength; });
    const int64_t minGap = (kEngineSampleRate * 6 / 100) / hop;
    std::vector<int64_t> chosen{0};
    for (const Onset& o : onsets) {
        if (static_cast<int>(chosen.size()) >= maxSlices) break;
        bool near = false;
        for (int64_t c : chosen) near |= std::llabs(c - o.hop) < minGap;
        if (!near) chosen.push_back(o.hop);
    }
    std::sort(chosen.begin(), chosen.end());
    out.clear();
    for (int64_t h : chosen) out.push_back(static_cast<double>(h * hop) / static_cast<double>(s.frames));
    return out;
}

}  // namespace pl8
