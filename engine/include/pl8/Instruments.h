#pragma once
// Instruments that turn notes into sound: a Sampler (one sample played at
// different pitches, or chopped into slices) and a Drum Rack (16 pads, one
// sample each). Voices are rendered on the audio thread without allocating.

#include <array>
#include <cstdint>
#include <limits>
#include <vector>

namespace pl8 {

struct SampleBuffer;

constexpr int kMaxVoices = 32;
constexpr int kDrumPads = 16;
constexpr int kDrumBaseNote = 36;   // C1 plays pad 1, like most drum machines
constexpr int kSliceBaseNote = 36;  // C1 plays slice 1
constexpr int64_t kNever = std::numeric_limits<int64_t>::max();

enum class InstrumentType { None = 0, Sampler = 1, DrumRack = 2 };

// ---- Specs: what the app sends (control thread) ---------------------------

struct SamplerSpec {
    int sampleId = -1;
    int rootNote = 60;        // the note that plays the sample at its own pitch
    float transpose = 0.0f;   // semitones
    float fineCents = 0.0f;
    float gain = 1.0f;        // linear
    float attack = 0.002f;    // seconds
    float decay = 0.0f;       // seconds
    float sustain = 1.0f;     // 0..1
    float release = 0.05f;    // seconds
    float start = 0.0f;       // 0..1 of the sample
    float end = 1.0f;
    bool oneShot = false;     // play to the end, ignoring note length
    bool mono = false;        // one note at a time; overlapping notes glide
    float glide = 0.0f;       // seconds, mono only
    std::vector<double> slices;  // slice start points (0..1); non-empty = slice mode
};

struct DrumPadSpec {
    int sampleId = -1;
    float gain = 1.0f;  // linear
    float pan = 0.0f;   // -1..1
    float tune = 0.0f;  // semitones
    int choke = 0;      // pads sharing a non-zero group cut each other off
};

struct InstrumentSpec {
    InstrumentType type = InstrumentType::None;
    SamplerSpec sampler;
    std::array<DrumPadSpec, kDrumPads> pads;
};

// ---- Resolved: sample pointers looked up, ready for the audio thread -------

struct ResolvedPad {
    const SampleBuffer* sample = nullptr;
    float gainL = 1.0f, gainR = 1.0f;
    double ratio = 1.0;
    int choke = 0;
};

struct ResolvedInstrument {
    InstrumentType type = InstrumentType::None;
    // Sampler
    const SampleBuffer* sample = nullptr;
    int rootNote = 60;
    double pitchOffset = 0.0;  // semitones (transpose + fine)
    float gain = 1.0f;
    float attack = 0, decay = 0, sustain = 1, release = 0.05f;  // seconds / level
    int64_t startFrame = 0, endFrame = 0;
    bool oneShot = false, mono = false;
    float glide = 0;
    std::vector<int64_t> sliceStarts;
    // Drum rack
    std::array<ResolvedPad, kDrumPads> pads;
};

// A note on the timeline, in engine samples.
struct NoteEvent {
    int64_t start;
    int64_t end;
    int pitch;
    float velocity;  // 0..1
};

// ---- Voices: audio-thread state ------------------------------------------

struct Voice {
    enum Stage : uint8_t { Attack, Decay, Sustain, Release, Off };
    bool active = false;
    bool sequenced = false;  // started by the timeline (vs. played live)
    bool oneShot = false;
    int note = 0;
    int pad = -1;
    int choke = 0;
    uint32_t age = 0;
    const SampleBuffer* sample = nullptr;
    double pos = 0.0, inc = 1.0;
    double glideMul = 1.0;
    int glideLeft = 0;
    int64_t endFrame = 0;
    float gainL = 1.0f, gainR = 1.0f;
    int delay = 0;
    int64_t releaseAt = kNever;
    Stage stage = Off;
    float env = 0.0f, attackStep = 1.0f, decayStep = 0.0f, sustain = 1.0f, releaseSamples = 1.0f,
          releaseStep = 0.0f;
};

// Per-channel state that lives across project edits (one per channel for live
// playback, fresh ones for an export).
struct ChannelState {
    float smoothL = 1.0f, smoothR = 1.0f;  // fader smoothing
    bool smoothInit = false;
    float scGain = 1.0f;  // sidechain ducking gain
    std::array<Voice, kMaxVoices> voices;
    uint32_t clock = 0;
};

// All functions below run on the audio thread (or the export thread).

void noteOn(ChannelState& st, const ResolvedInstrument& inst, int note, float velocity, int delay,
            int64_t releaseAt, bool sequenced);
// Releases live-played voices holding `note`.
void noteOff(ChannelState& st, const ResolvedInstrument& inst, int note);
// Releases (or quickly fades, if `fast`) every voice the timeline started.
void releaseSequenced(ChannelState& st, bool fast);
void killAll(ChannelState& st);
// Stops voices whose sample is not in `liveSamples` (sorted).
void dropVoicesNotIn(ChannelState& st, const std::vector<const SampleBuffer*>& liveSamples);
// Adds the voices' output for frames [pos, pos + frames) to L and R.
void renderVoices(ChannelState& st, int64_t pos, int frames, float* L, float* R);
int activeVoices(const ChannelState& st);

// Finds up to `maxSlices` hits (drum hits, notes) in a sample; returns slice
// start points as fractions of its length, always starting with 0.
std::vector<double> detectTransients(const SampleBuffer& s, int maxSlices);

}  // namespace pl8
