#pragma once
// PL8 audio engine: a tree of channels (Master -> groups -> sub-channels),
// sample clips placed on a beat timeline, a transport and offline export.
//
// Threading model
//  * "Control" calls (everything except process()) may come from any
//    non-real-time thread; they are serialised by an internal mutex that the
//    audio thread never touches.
//  * process() runs on the real-time audio thread. It never locks, allocates
//    or frees: structure changes arrive as immutable RenderGraph snapshots
//    through a Mailbox, and live values (fader, pan, mute, solo, transport)
//    are atomics.

#include <atomic>
#include <cstdint>
#include <cstdio>
#include <map>
#include <memory>
#include <mutex>
#include <vector>

#include "pl8/Instruments.h"
#include "pl8/Mailbox.h"

namespace pl8 {

constexpr int kEngineSampleRate = 48000;
constexpr int kMaxBlockFrames = 1024;

struct SampleBuffer {
    int channels = 1;  // 1 or 2
    int64_t frames = 0;
    std::vector<float> data;  // interleaved, at kEngineSampleRate
};

// Live parameters of one channel. Written by the control thread, read by the
// audio thread.
struct ChannelParams {
    std::atomic<float> gain{1.0f};  // linear
    std::atomic<float> pan{0.0f};   // -1 (left) .. +1 (right)
    std::atomic<bool> mute{false};
    std::atomic<bool> solo{false};
    std::atomic<float> peakL{0.0f};  // post-fader peak since last read
    std::atomic<float> peakR{0.0f};
    std::atomic<int> voices{0};  // sounding voices, written by the audio thread
    // Sidechain ducking: this channel turns down whenever the source channel
    // (and everything inside it, if it's a group) hits. -1 = off.
    std::atomic<int> scSource{-1};
    std::atomic<float> scDepth{0.0f};     // 0..1: how far it ducks
    std::atomic<float> scRelease{0.15f};  // seconds to come back up
    std::atomic<float> scDuck{0.0f};      // deepest duck since last read, for the UI
};

struct ClipSpec {
    int channelId;
    int sampleId;
    double startBeat;
    float gain;  // linear
};

// A note for the timeline, in beats from the start of the song.
struct NoteSpec {
    int channelId;
    double startBeat;
    double lengthBeats;
    int pitch;       // MIDI note number, 60 = middle C
    float velocity;  // 0..1
};

// A note played live (on-screen keys, pads, MIDI keyboard).
struct LiveNote {
    int channelId;
    int pitch;
    float velocity;  // 0 = note off
};

enum class ExportFormat { Pcm16 = 16, Pcm24 = 24, Float32 = 32 };

struct RenderGraph;
struct PreviewState;

class Engine {
public:
    Engine();
    ~Engine();

    // ---- Samples (control thread) ----
    // `interleaved` holds frames*channels floats at `sampleRate`. Channels
    // beyond two are folded down to stereo. Resampled to the engine rate.
    void loadSample(int sampleId, const float* interleaved, int64_t frames, int channels,
                    int sampleRate);
    void removeSample(int sampleId);
    double sampleLengthSeconds(int sampleId) const;

    // ---- Project structure (control thread) ----
    // Channel 0 must be the master and have parent -1. Parents must appear
    // before their children.
    void setChannels(const std::vector<int>& ids, const std::vector<int>& parents);
    void setClips(const std::vector<ClipSpec>& clips);
    void setNotes(const std::vector<NoteSpec>& notes);
    // Sets (or, with type None, removes) the instrument on a channel.
    void setInstrument(int channelId, const InstrumentSpec& spec);
    void setTempo(double bpm);
    void setLoop(bool enabled, double startBeat, double endBeat);

    // ---- Live parameters (control thread, cheap, no rebuild) ----
    void setChannelParams(int channelId, float gainLinear, float pan, bool mute, bool solo);
    // Ducks `channelId` from `sourceId` (-1 turns it off). depth 0..1, release in seconds.
    void setSidechain(int channelId, int sourceId, float depth, float releaseSeconds);
    // How far the channel ducked since the previous call, 0 (not at all) .. 1.
    float readDuck(int channelId);
    // Returns the peak since the previous call, or 0 for unknown channels.
    void readPeak(int channelId, float* left, float* right);

    // ---- Transport ----
    void play();
    void stop();
    bool isPlaying() const { return playing_.load(); }
    void setPositionBeats(double beat);
    double positionBeats() const;

    // ---- Live playing (any thread; never blocks the audio thread) ----
    void liveNote(int channelId, int pitch, float velocity);
    // Voices sounding on a channel (for tests and meters).
    int voiceCount(int channelId);

    // ---- Analysis ----
    // Slice points (0..1) at the hits in a sample, for slicing in the Sampler.
    std::vector<double> detectSlices(int sampleId, int maxSlices) const;

    // ---- Sample preview (browser audition) ----
    void preview(int sampleId);
    void stopPreview();

    // ---- Audio thread ----
    // Renders `frames` interleaved stereo frames into `out`.
    void process(float* out, int frames);

    // ---- Export (control thread; blocks until done) ----
    // Renders the whole song (beat 0 to the end of the last clip, plus
    // `tailSeconds`) as a WAV file. Returns false on I/O failure.
    bool exportWav(FILE* file, ExportFormat format, double tailSeconds = 0.0);
    // Progress of a running export, 0..1.
    float exportProgress() const { return exportProgress_.load(); }
    // Length of the song in beats (end of the last clip).
    double songLengthBeats() const;

private:
    void rebuild();
    RenderGraph* buildGraph(bool forExport) const;
    std::shared_ptr<ChannelParams> paramsFor(int channelId);
    double tailSecondsFor(const InstrumentSpec& spec) const;

    mutable std::mutex mu_;  // guards the control-side model below

    // Control-side model.
    std::map<int, std::shared_ptr<const SampleBuffer>> samples_;
    std::map<int, std::shared_ptr<ChannelParams>> params_;
    std::vector<int> channelIds_;
    std::vector<int> channelParents_;
    std::vector<ClipSpec> clips_;
    std::vector<NoteSpec> notes_;
    std::map<int, InstrumentSpec> instruments_;
    std::map<int, std::shared_ptr<ChannelState>> states_;  // live voices per channel
    double bpm_ = 128.0;
    bool loopEnabled_ = false;
    double loopStart_ = 0.0;
    double loopEnd_ = 16.0;

    Mailbox<RenderGraph> graphBox_;
    Mailbox<PreviewState> previewBox_;

    // Transport (shared).
    std::atomic<bool> playing_{false};
    std::atomic<double> positionSamples_{0.0};
    std::atomic<double> seekRequestBeats_{-1.0};
    std::atomic<double> samplesPerBeat_{0.0};

    // Live notes: any number of producers (serialised by liveMu_), one consumer.
    std::mutex liveMu_;
    SpscRing<LiveNote, 1024> liveQueue_;

    // Audio-thread state.
    int64_t previewPos_ = 0;
    bool wasPlaying_ = false;
    int64_t expectedPos_ = -1;


    std::atomic<float> exportProgress_{0.0f};
};

// Band-limited (windowed-sinc) resampler used when importing samples.
std::vector<float> resample(const float* interleaved, int64_t frames, int channels, int fromRate,
                            int toRate, int64_t* outFrames);

}  // namespace pl8
