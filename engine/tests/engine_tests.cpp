// Host-side tests for the PL8 engine. Build with CMake on any desktop OS:
//   cmake -S engine -B build/engine && cmake --build build/engine && ctest --test-dir build/engine

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <atomic>
#include <thread>
#include <vector>

#include "pl8/Engine.h"

using namespace pl8;

static int failures = 0;
#define CHECK(cond)                                                       \
    do {                                                                  \
        if (!(cond)) {                                                    \
            std::fprintf(stderr, "%s:%d: CHECK failed: %s\n", __FILE__, __LINE__, #cond); \
            ++failures;                                                   \
        }                                                                 \
    } while (0)
#define CHECK_NEAR(a, b, tol) CHECK(std::fabs((a) - (b)) <= (tol))

constexpr double kSpb128 = kEngineSampleRate * 60.0 / 128.0;  // samples per beat at 128 BPM

// Renders `frames` of audio and returns interleaved stereo.
static std::vector<float> run(Engine& e, int frames, int block = 480) {
    std::vector<float> out(static_cast<size_t>(frames) * 2);
    for (int done = 0; done < frames; done += block) {
        const int n = std::min(block, frames - done);
        e.process(out.data() + done * 2, n);
    }
    return out;
}

static void loadImpulse(Engine& e, int id, float value = 1.0f) {
    std::vector<float> s(64, 0.0f);
    s[0] = value;
    e.loadSample(id, s.data(), 64, 1, kEngineSampleRate);
}

// Master(0) -> Drums(1) -> Kick(2), Snare(3); Master -> Bass(4)
static void buildTree(Engine& e) {
    e.setChannels({0, 1, 2, 3, 4}, {-1, 0, 1, 1, 0});
}

static void testResamplerKeepsPitchAndLevel() {
    const int from = 44100, to = 48000;
    const int frames = from;  // 1 second
    std::vector<float> sine(frames);
    for (int i = 0; i < frames; ++i) sine[i] = 0.5f * std::sin(2 * M_PI * 1000.0 * i / from);
    int64_t outFrames = 0;
    std::vector<float> out = resample(sine.data(), frames, 1, from, to, &outFrames);
    CHECK(std::llabs(outFrames - to) <= 1);
    // Peak level in the steady middle section.
    float peak = 0;
    for (int64_t i = to / 4; i < 3 * to / 4; ++i) peak = std::max(peak, std::fabs(out[i]));
    CHECK_NEAR(peak, 0.5f, 0.01f);
    // Count upward zero crossings over 0.5 s: should be ~500 for 1 kHz.
    int crossings = 0;
    for (int64_t i = to / 4 + 1; i < 3 * to / 4; ++i) {
        if (out[i - 1] < 0 && out[i] >= 0) ++crossings;
    }
    CHECK(std::abs(crossings - 500) <= 1);
}

static void testClipPlaysAtItsBeat() {
    Engine e;
    buildTree(e);
    loadImpulse(e, 7);
    e.setClips({{2, 7, 1.0, 1.0f}});  // kick at beat 1
    e.play();
    auto out = run(e, static_cast<int>(kSpb128 * 2));
    const size_t at = static_cast<size_t>(std::llround(kSpb128));
    CHECK_NEAR(out[at * 2], 1.0f, 1e-6f);
    CHECK_NEAR(out[at * 2 + 1], 1.0f, 1e-6f);
    float elsewhere = 0;
    for (size_t i = 0; i < out.size() / 2; ++i) {
        if (i != at) elsewhere = std::max(elsewhere, std::fabs(out[i * 2]));
    }
    CHECK(elsewhere == 0.0f);
}

static void testGroupFaderMuteAndSolo() {
    Engine e;
    buildTree(e);
    loadImpulse(e, 7);
    // Kick and bass both hit at beat 0.
    e.setClips({{2, 7, 0.0, 1.0f}, {4, 7, 0.0, 1.0f}});
    e.play();

    // Fader moves are smoothed over one block, so render one block before
    // rewinding and measuring.
    auto settleAndRun = [&e]() {
        run(e, 480);
        e.setPositionBeats(0);
        return run(e, 256);
    };

    // Lower Bass so the sum stays below the output ceiling.
    e.setChannelParams(4, 0.25f, 0.0f, false, false);
    // Group fader scales its children: Drums at 0.5 -> kick 0.5 + bass 0.25.
    e.setChannelParams(1, 0.5f, 0.0f, false, false);
    auto out = settleAndRun();
    CHECK_NEAR(out[0], 0.75f, 1e-6f);

    // Mute the group: only bass remains.
    e.setChannelParams(1, 1.0f, 0.0f, true, false);
    out = settleAndRun();
    CHECK_NEAR(out[0], 0.25f, 1e-6f);

    // Solo the kick: bass is silenced, drums/master pass through.
    e.setChannelParams(1, 0.5f, 0.0f, false, false);
    e.setChannelParams(2, 1.0f, 0.0f, false, true);
    out = settleAndRun();
    CHECK_NEAR(out[0], 0.5f, 1e-6f);

    // Pan hard left: right side silent.
    e.setChannelParams(2, 1.0f, -1.0f, false, true);
    out = settleAndRun();
    CHECK_NEAR(out[0], 0.5f, 1e-6f);
    CHECK_NEAR(out[1], 0.0f, 1e-6f);
}

static void testLoopWraps() {
    Engine e;
    buildTree(e);
    loadImpulse(e, 7);
    e.setClips({{2, 7, 0.0, 1.0f}});
    e.setLoop(true, 0.0, 1.0);  // one-beat loop
    e.play();
    const int frames = static_cast<int>(kSpb128 * 3);
    auto out = run(e, frames);
    int hits = 0;
    for (int i = 0; i < frames; ++i) {
        if (out[i * 2] > 0.5f) ++hits;
    }
    CHECK(hits == 3);
    CHECK(e.positionBeats() < 1.0);
}

static void testTempoChangeKeepsBeat() {
    Engine e;
    buildTree(e);
    e.play();
    run(e, static_cast<int>(kSpb128 * 2));  // two beats
    CHECK_NEAR(e.positionBeats(), 2.0, 0.01);
    e.setTempo(64.0);
    run(e, 1);
    CHECK_NEAR(e.positionBeats(), 2.0, 0.01);
}

static void testDeletingChannelWhilePlaying() {
    Engine e;
    buildTree(e);
    loadImpulse(e, 7);
    e.setClips({{3, 7, 0.0, 1.0f}});
    e.play();
    run(e, 1000);
    e.setChannels({0, 1, 2, 4}, {-1, 0, 1, 0});  // snare removed
    e.removeSample(7);
    auto out = run(e, 1000);
    CHECK(out[0] == 0.0f || std::isfinite(out[0]));
}

static void testExportWav24() {
    Engine e;
    buildTree(e);
    std::vector<float> tone(4800);
    for (size_t i = 0; i < tone.size(); ++i) tone[i] = 0.25f;
    e.loadSample(9, tone.data(), static_cast<int64_t>(tone.size()), 1, kEngineSampleRate);
    e.setClips({{2, 9, 0.0, 1.0f}, {4, 9, 1.0, 1.0f}});

    const char* path = "pl8_test_export.wav";
    FILE* f = std::fopen(path, "wb");
    CHECK(f != nullptr);
    CHECK(e.exportWav(f, ExportFormat::Pcm24));
    std::fclose(f);

    f = std::fopen(path, "rb");
    std::vector<uint8_t> bytes;
    int c;
    while ((c = std::fgetc(f)) != EOF) bytes.push_back(static_cast<uint8_t>(c));
    std::fclose(f);
    std::remove(path);

    const int64_t frames = static_cast<int64_t>(std::llround(kSpb128)) + 4800;
    CHECK(bytes.size() == 44 + static_cast<size_t>(frames) * 6);
    CHECK(std::memcmp(bytes.data(), "RIFF", 4) == 0);
    CHECK(std::memcmp(bytes.data() + 8, "WAVE", 4) == 0);
    // First frame, left channel: 0.25 in 24-bit.
    const int32_t s = bytes[44] | (bytes[45] << 8) | (static_cast<int8_t>(bytes[46]) << 16);
    CHECK(std::abs(s - static_cast<int32_t>(0.25 * 8388607)) <= 1);
    CHECK_NEAR(e.exportProgress(), 1.0f, 1e-6f);
}

// Edits the project from this thread while another thread plays audio, the
// way the UI and the audio callback run on a phone. Run under
// ThreadSanitizer (-DPL8_SANITIZE=thread) to catch data races.
static void testConcurrentEditsWhilePlaying() {
    Engine e;
    buildTree(e);
    loadImpulse(e, 1);
    e.play();
    std::atomic<bool> running{true};
    std::thread audio([&] {
        std::vector<float> out(512 * 2);
        while (running.load()) e.process(out.data(), 512);
    });
    for (int i = 0; i < 2000; ++i) {
        e.setClips({{2, 1, (i % 8) * 0.25, 1.0f}, {4, 1, 0.5, 0.5f}});
        e.setChannelParams(1, (i % 10) / 10.0f, 0.0f, i % 3 == 0, i % 7 == 0);
        if (i % 50 == 0) {
            e.setChannels({0, 1, 2, 4}, {-1, 0, 1, 0});
            e.setChannels({0, 1, 2, 3, 4}, {-1, 0, 1, 1, 0});
            e.setTempo(100 + i % 60);
            loadImpulse(e, 2 + i % 3);
            e.preview(1);
        }
        float l, r;
        e.readPeak(2, &l, &r);
        (void)e.positionBeats();
    }
    running.store(false);
    audio.join();
}

// ---- Stage 2: instruments ------------------------------------------------

static void loadSine(Engine& e, int id, double freq, double seconds) {
    const int n = static_cast<int>(seconds * kEngineSampleRate);
    std::vector<float> s(n);
    for (int i = 0; i < n; ++i) s[i] = 0.5f * static_cast<float>(std::sin(2 * M_PI * freq * i / kEngineSampleRate));
    e.loadSample(id, s.data(), n, 1, kEngineSampleRate);
}

static double measureFreq(const std::vector<float>& stereo, size_t from, size_t to) {
    int crossings = 0;
    for (size_t i = from + 1; i < to; ++i) {
        if (stereo[(i - 1) * 2] < 0 && stereo[i * 2] >= 0) ++crossings;
    }
    return crossings * static_cast<double>(kEngineSampleRate) / (to - from);
}

static float peakIn(const std::vector<float>& stereo, size_t from, size_t to) {
    float p = 0;
    for (size_t i = from; i < to && i * 2 < stereo.size(); ++i) p = std::max(p, std::fabs(stereo[i * 2]));
    return p;
}

static InstrumentSpec samplerSpec(int sampleId, int root = 69) {
    InstrumentSpec spec;
    spec.type = InstrumentType::Sampler;
    spec.sampler.sampleId = sampleId;
    spec.sampler.rootNote = root;
    spec.sampler.attack = 0.0f;
    spec.sampler.release = 0.005f;
    return spec;
}

static void testSamplerPlaysNotesAtPitch() {
    Engine e;
    buildTree(e);
    loadSine(e, 1, 440.0, 2.0);  // A4
    e.setInstrument(4, samplerSpec(1));
    // Beat 0: A4 (440 Hz) for one beat; beat 2: A5 (880 Hz) for one beat.
    e.setNotes({{4, 0.0, 1.0, 69, 1.0f}, {4, 2.0, 1.0, 81, 1.0f}});
    e.play();
    auto out = run(e, static_cast<int>(kSpb128 * 4));
    const size_t b = static_cast<size_t>(kSpb128);
    CHECK(std::fabs(measureFreq(out, b / 10, b * 9 / 10) - 440.0) < 5.0);
    CHECK(std::fabs(measureFreq(out, 2 * b + b / 10, 2 * b + b * 9 / 10) - 880.0) < 10.0);
    // The note stops after its length (plus the 5 ms release).
    CHECK(peakIn(out, b + 480, 2 * b - 10) < 1e-4f);
    CHECK(peakIn(out, b / 2, b / 2 + 200) > 0.4f);
}

static void testDrumRackPadsAndChoke() {
    Engine e;
    buildTree(e);
    loadSine(e, 10, 100.0, 1.0);   // "kick"
    loadSine(e, 11, 3000.0, 1.0);  // "open hat"
    loadSine(e, 12, 5000.0, 1.0);  // "closed hat"
    InstrumentSpec spec;
    spec.type = InstrumentType::DrumRack;
    spec.pads[0].sampleId = 10;
    spec.pads[2].sampleId = 11;
    spec.pads[2].choke = 1;
    spec.pads[3].sampleId = 12;
    spec.pads[3].choke = 1;
    e.setInstrument(2, spec);
    // Pad 1 (note 36) at beat 0, open hat (38) at beat 1, closed hat (39) chokes it at beat 1.5.
    e.setNotes({{2, 0.0, 0.25, 36, 1.0f}, {2, 1.0, 0.25, 38, 1.0f}, {2, 1.5, 0.25, 39, 1.0f}});
    e.play();
    auto out = run(e, static_cast<int>(kSpb128 * 2));
    const size_t b = static_cast<size_t>(kSpb128);
    // Drums are one-shots: the kick keeps ringing after its short note.
    CHECK(std::fabs(measureFreq(out, b / 2, b - 10) - 100.0) < 3.0);
    CHECK(std::fabs(measureFreq(out, b + 100, b + b / 2 - 10) - 3000.0) < 60.0);
    // After the choke only the closed hat (and kick) remain: no 3 kHz left.
    // Check by silencing the kick channel content: measure with the kick gone.
    Engine e2;
    buildTree(e2);
    loadSine(e2, 11, 3000.0, 1.0);
    loadSine(e2, 12, 5000.0, 0.001);  // a tiny closed hat
    e2.setInstrument(2, spec);
    InstrumentSpec spec2 = spec;
    spec2.pads[0].sampleId = -1;
    e2.setInstrument(2, spec2);
    e2.setNotes({{2, 0.0, 0.25, 38, 1.0f}, {2, 0.5, 0.25, 39, 1.0f}});
    e2.play();
    auto out2 = run(e2, static_cast<int>(kSpb128));
    CHECK(peakIn(out2, b / 4, b / 2 - 10) > 0.3f);    // open hat ringing
    CHECK(peakIn(out2, b / 2 + 400, b) < 1e-4f);       // choked
}

static void testLiveNotesWhileStopped() {
    Engine e;
    buildTree(e);
    loadSine(e, 1, 440.0, 2.0);
    e.setInstrument(4, samplerSpec(1));
    run(e, 480);
    e.liveNote(4, 69, 1.0f);
    auto out = run(e, 4800);
    CHECK(peakIn(out, 100, 4800) > 0.4f);
    CHECK(e.voiceCount(4) == 1);
    e.liveNote(4, 69, 0.0f);  // note off
    run(e, 4800);
    out = run(e, 4800);
    CHECK(peakIn(out, 0, 4800) < 1e-4f);
    CHECK(e.voiceCount(4) == 0);
    CHECK(e.positionBeats() == 0.0);  // transport did not move
}

static void testMonoGlide() {
    Engine e;
    buildTree(e);
    loadSine(e, 1, 110.0, 4.0);
    InstrumentSpec spec = samplerSpec(1, 45);  // A2
    spec.sampler.mono = true;
    spec.sampler.glide = 0.05f;
    e.setInstrument(4, spec);
    // Overlapping notes: A2 for two beats, A3 from beat 1 -> slides up an octave.
    e.setNotes({{4, 0.0, 2.0, 45, 1.0f}, {4, 1.0, 1.0, 57, 1.0f}});
    e.play();
    auto out = run(e, static_cast<int>(kSpb128 * 2));
    const size_t b = static_cast<size_t>(kSpb128);
    CHECK(std::fabs(measureFreq(out, b / 10, b - 10) - 110.0) < 4.0);
    CHECK(std::fabs(measureFreq(out, b + 4800, 2 * b - 10) - 220.0) < 6.0);
    // Only one voice was used (legato), and there is no gap at the change.
    CHECK(peakIn(out, b, b + 2400) > 0.4f);
}

static void testSlicesAndTransientDetection() {
    Engine e;
    buildTree(e);
    // Four "hits" a quarter second apart, each a decaying 200 Hz burst.
    const int n = kEngineSampleRate;
    std::vector<float> s(n, 0.0f);
    for (int hit = 0; hit < 4; ++hit) {
        for (int i = 0; i < n / 4; ++i) {
            s[hit * n / 4 + i] = 0.8f * std::exp(-i / 2000.0f) * std::sin(2 * M_PI * 200 * i / kEngineSampleRate);
        }
    }
    e.loadSample(5, s.data(), n, 1, kEngineSampleRate);
    auto slices = e.detectSlices(5, 16);
    CHECK(slices.size() == 4);
    for (size_t i = 0; i < slices.size() && i < 4; ++i) CHECK(std::fabs(slices[i] - i * 0.25) < 0.01);

    InstrumentSpec spec = samplerSpec(5);
    spec.sampler.slices = slices;
    spec.sampler.oneShot = true;
    e.setInstrument(4, spec);
    // Slice 3 (note 38) at beat 0: plays samples from 0.5 s on, so the burst starts immediately.
    e.setNotes({{4, 0.0, 0.1, 38, 1.0f}});
    e.play();
    auto out = run(e, n / 4);
    CHECK(peakIn(out, 0, 600) > 0.3f);  // slices start just before the hit
    CHECK(peakIn(out, n / 4 - 300, n / 4) < 0.05f);  // stops at the slice end
}

static void testExportIncludesNotesAndTails() {
    Engine e;
    buildTree(e);
    loadSine(e, 1, 440.0, 2.0);
    InstrumentSpec spec = samplerSpec(1);
    spec.sampler.release = 0.5f;
    e.setInstrument(4, spec);
    e.setNotes({{4, 0.0, 1.0, 69, 1.0f}});
    CHECK_NEAR(e.songLengthBeats(), 1.0, 1e-9);
    const char* path = "pl8_test_notes.wav";
    FILE* f = std::fopen(path, "wb");
    CHECK(e.exportWav(f, ExportFormat::Float32));
    std::fclose(f);
    f = std::fopen(path, "rb");
    std::fseek(f, 0, SEEK_END);
    const long size = std::ftell(f);
    std::fclose(f);
    std::remove(path);
    // One beat plus the half-second release tail, as 32-bit stereo.
    const long frames = static_cast<long>(std::llround(kSpb128)) + kEngineSampleRate / 2;
    CHECK(std::labs(size - (58 + frames * 8)) <= 16);
}

static void testRemovingSampleStopsVoices() {
    Engine e;
    buildTree(e);
    loadSine(e, 1, 440.0, 2.0);
    e.setInstrument(4, samplerSpec(1));
    e.liveNote(4, 69, 1.0f);
    run(e, 1000);
    CHECK(e.voiceCount(4) == 1);
    e.removeSample(1);  // the voice must stop before the sample is freed
    auto out = run(e, 1000);
    CHECK(peakIn(out, 0, 1000) == 0.0f);
    CHECK(e.voiceCount(4) == 0);
}

static void testConcurrentLiveNotes() {
    Engine e;
    buildTree(e);
    loadSine(e, 1, 440.0, 1.0);
    e.setInstrument(4, samplerSpec(1));
    std::atomic<bool> running{true};
    std::thread audio([&] {
        std::vector<float> out(256 * 2);
        while (running.load()) e.process(out.data(), 256);
    });
    std::thread keys([&] {
        for (int i = 0; i < 3000; ++i) e.liveNote(4, 40 + i % 40, (i % 2) ? 0.0f : 0.8f);
    });
    for (int i = 0; i < 300; ++i) {
        e.setNotes({{4, (i % 4) * 0.5, 0.25, 60 + i % 12, 1.0f}});
        if (i % 30 == 0) {
            InstrumentSpec spec = samplerSpec(1);
            spec.sampler.mono = i % 60 == 0;
            e.setInstrument(4, spec);
            loadSine(e, 2 + i % 2, 220.0, 0.2);
        }
        if (i % 50 == 0) e.play();
        if (i % 70 == 0) e.stop();
    }
    keys.join();
    running.store(false);
    audio.join();
}

// Bass ducks whenever the Drums group (here: its kick) hits, even with the
// kick muted ("ghost kick") or the bass soloed, then comes back up.
static void testSidechainDucksFromGroup() {
    Engine e;
    buildTree(e);
    std::vector<float> kick(static_cast<size_t>(0.02 * kEngineSampleRate), 0.9f);  // 20 ms hit
    e.loadSample(8, kick.data(), static_cast<int64_t>(kick.size()), 1, kEngineSampleRate);
    loadSine(e, 9, 220.0, 2.0);
    e.setClips({{2, 8, 0.0, 1.0f}, {4, 9, 0.0, 1.0f}});
    e.setChannelParams(2, 1.0f, 0.0f, true, false);  // kick muted: only bass is heard

    const auto ms = [](double t) { return static_cast<size_t>(t * kEngineSampleRate / 1000.0); };
    auto render = [&]() {
        e.setPositionBeats(0);
        e.play();
        auto out = run(e, ms(600));
        e.stop();
        return out;
    };

    auto dry = render();
    CHECK(peakIn(dry, ms(5), ms(20)) > 0.45f);

    e.setSidechain(4, 1, 1.0f, 0.2f);
    auto out = render();
    CHECK(peakIn(out, ms(5), ms(20)) < 0.05f);    // ducked while the kick plays
    CHECK(peakIn(out, ms(450), ms(500)) > 0.45f);  // back up after the release
    CHECK(e.readDuck(4) > 0.9f);

    // Half depth: about half the level under the kick.
    e.setSidechain(4, 1, 0.5f, 0.2f);
    out = render();
    CHECK_NEAR(peakIn(out, ms(5), ms(20)), 0.25f, 0.05f);

    // Soloing the bass keeps the pump.
    e.setSidechain(4, 1, 1.0f, 0.2f);
    e.setChannelParams(4, 1.0f, 0.0f, false, true);
    out = render();
    CHECK(peakIn(out, ms(5), ms(20)) < 0.05f);

    // Off again.
    e.setSidechain(4, -1, 1.0f, 0.2f);
    out = render();
    CHECK(peakIn(out, ms(5), ms(20)) > 0.45f);

    // A channel can't duck itself.
    e.setSidechain(4, 4, 1.0f, 0.2f);
    out = render();
    CHECK(peakIn(out, ms(5), ms(20)) > 0.45f);
}

int main() {
    testSidechainDucksFromGroup();
    testSamplerPlaysNotesAtPitch();
    testDrumRackPadsAndChoke();
    testLiveNotesWhileStopped();
    testMonoGlide();
    testSlicesAndTransientDetection();
    testExportIncludesNotesAndTails();
    testRemovingSampleStopsVoices();
    testConcurrentLiveNotes();
    testConcurrentEditsWhilePlaying();
    testResamplerKeepsPitchAndLevel();
    testClipPlaysAtItsBeat();
    testGroupFaderMuteAndSolo();
    testLoopWraps();
    testTempoChangeKeepsBeat();
    testDeletingChannelWhilePlaying();
    testExportWav24();
    if (failures == 0) std::printf("All engine tests passed\n");
    return failures == 0 ? 0 : 1;
}
