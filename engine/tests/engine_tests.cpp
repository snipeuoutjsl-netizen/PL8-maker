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

int main() {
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
