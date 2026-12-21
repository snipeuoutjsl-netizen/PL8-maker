// JNI bindings for com.pl8maker.audio.NativeEngine.

#include <jni.h>
#include <unistd.h>

#include <algorithm>
#include <cstdio>
#include <memory>
#include <vector>

#include "OboePlayer.h"
#include "pl8/Engine.h"

using pl8::Engine;
using pl8::OboePlayer;

namespace {

Engine& engine() {
    static Engine e;
    return e;
}

OboePlayer& player() {
    static OboePlayer p(engine());
    return p;
}

template <typename T, typename A, typename Get, typename Release>
std::vector<T> copyArray(JNIEnv* env, A arr, Get get, Release release) {
    std::vector<T> out;
    if (arr == nullptr) return out;
    const jsize n = env->GetArrayLength(arr);
    out.resize(static_cast<size_t>(n));
    auto* p = (env->*get)(arr, nullptr);
    for (jsize i = 0; i < n; ++i) out[i] = static_cast<T>(p[i]);
    (env->*release)(arr, p, JNI_ABORT);
    return out;
}

std::vector<int> ints(JNIEnv* env, jintArray a) {
    return copyArray<int>(env, a, &JNIEnv::GetIntArrayElements, &JNIEnv::ReleaseIntArrayElements);
}

std::vector<double> doubles(JNIEnv* env, jdoubleArray a) {
    return copyArray<double>(env, a, &JNIEnv::GetDoubleArrayElements, &JNIEnv::ReleaseDoubleArrayElements);
}

std::vector<float> floats(JNIEnv* env, jfloatArray a) {
    return copyArray<float>(env, a, &JNIEnv::GetFloatArrayElements, &JNIEnv::ReleaseFloatArrayElements);
}

}  // namespace

#define FN(name) Java_com_pl8maker_audio_NativeEngine_##name

extern "C" {

JNIEXPORT jboolean JNICALL FN(startAudio)(JNIEnv*, jobject) { return player().start(); }

JNIEXPORT void JNICALL FN(stopAudio)(JNIEnv*, jobject) { player().stop(); }

JNIEXPORT jstring JNICALL FN(outputInfo)(JNIEnv* env, jobject) {
    return env->NewStringUTF(player().describe().c_str());
}

JNIEXPORT void JNICALL FN(loadSample)(JNIEnv* env, jobject, jint id, jfloatArray data, jint channels,
                                      jint sampleRate) {
    const jsize n = env->GetArrayLength(data);
    if (channels <= 0) return;
    jfloat* p = env->GetFloatArrayElements(data, nullptr);
    engine().loadSample(id, p, n / channels, channels, sampleRate);
    env->ReleaseFloatArrayElements(data, p, JNI_ABORT);
}

JNIEXPORT void JNICALL FN(removeSample)(JNIEnv*, jobject, jint id) { engine().removeSample(id); }

JNIEXPORT void JNICALL FN(setChannels)(JNIEnv* env, jobject, jintArray ids, jintArray parents) {
    engine().setChannels(ints(env, ids), ints(env, parents));
}

JNIEXPORT void JNICALL FN(setClips)(JNIEnv* env, jobject, jintArray channelIds, jintArray sampleIds,
                                    jdoubleArray startBeats, jfloatArray gains) {
    auto ch = ints(env, channelIds);
    auto sm = ints(env, sampleIds);
    auto st = copyArray<double>(env, startBeats, &JNIEnv::GetDoubleArrayElements,
                                &JNIEnv::ReleaseDoubleArrayElements);
    auto gn = copyArray<float>(env, gains, &JNIEnv::GetFloatArrayElements, &JNIEnv::ReleaseFloatArrayElements);
    std::vector<pl8::ClipSpec> clips;
    const size_t n = std::min({ch.size(), sm.size(), st.size(), gn.size()});
    clips.reserve(n);
    for (size_t i = 0; i < n; ++i) clips.push_back({ch[i], sm[i], st[i], gn[i]});
    engine().setClips(clips);
}

JNIEXPORT void JNICALL FN(setNotes)(JNIEnv* env, jobject, jintArray channelIds, jdoubleArray starts,
                                    jdoubleArray lengths, jintArray pitches, jfloatArray velocities) {
    auto ch = ints(env, channelIds);
    auto st = doubles(env, starts);
    auto ln = doubles(env, lengths);
    auto pt = ints(env, pitches);
    auto vl = floats(env, velocities);
    const size_t n = std::min({ch.size(), st.size(), ln.size(), pt.size(), vl.size()});
    std::vector<pl8::NoteSpec> notes;
    notes.reserve(n);
    for (size_t i = 0; i < n; ++i) notes.push_back({ch[i], st[i], ln[i], pt[i], vl[i]});
    engine().setNotes(notes);
}

// p: root, transpose, fine, gain, attack, decay, sustain, release, start, end,
//    oneShot, mono, glide
JNIEXPORT void JNICALL FN(setSampler)(JNIEnv* env, jobject, jint channelId, jint sampleId, jfloatArray params,
                                      jdoubleArray slices) {
    auto p = floats(env, params);
    if (p.size() < 13) return;
    pl8::InstrumentSpec spec;
    spec.type = pl8::InstrumentType::Sampler;
    pl8::SamplerSpec& s = spec.sampler;
    s.sampleId = sampleId;
    s.rootNote = static_cast<int>(p[0]);
    s.transpose = p[1];
    s.fineCents = p[2];
    s.gain = p[3];
    s.attack = p[4];
    s.decay = p[5];
    s.sustain = p[6];
    s.release = p[7];
    s.start = p[8];
    s.end = p[9];
    s.oneShot = p[10] != 0.0f;
    s.mono = p[11] != 0.0f;
    s.glide = p[12];
    s.slices = doubles(env, slices);
    engine().setInstrument(channelId, spec);
}

JNIEXPORT void JNICALL FN(setDrumRack)(JNIEnv* env, jobject, jint channelId, jintArray sampleIds, jfloatArray gains,
                                       jfloatArray pans, jfloatArray tunes, jintArray chokes) {
    auto id = ints(env, sampleIds);
    auto gn = floats(env, gains);
    auto pn = floats(env, pans);
    auto tn = floats(env, tunes);
    auto ck = ints(env, chokes);
    pl8::InstrumentSpec spec;
    spec.type = pl8::InstrumentType::DrumRack;
    for (size_t i = 0; i < spec.pads.size() && i < id.size() && i < gn.size() && i < pn.size() && i < tn.size() && i < ck.size(); ++i) {
        spec.pads[i] = {id[i], gn[i], pn[i], tn[i], ck[i]};
    }
    engine().setInstrument(channelId, spec);
}

JNIEXPORT void JNICALL FN(clearInstrument)(JNIEnv*, jobject, jint channelId) {
    engine().setInstrument(channelId, pl8::InstrumentSpec());
}

JNIEXPORT void JNICALL FN(liveNote)(JNIEnv*, jobject, jint channelId, jint pitch, jfloat velocity) {
    engine().liveNote(channelId, pitch, velocity);
}

JNIEXPORT jdoubleArray JNICALL FN(detectSlices)(JNIEnv* env, jobject, jint sampleId, jint maxSlices) {
    auto v = engine().detectSlices(sampleId, maxSlices);
    jdoubleArray arr = env->NewDoubleArray(static_cast<jsize>(v.size()));
    env->SetDoubleArrayRegion(arr, 0, static_cast<jsize>(v.size()), v.data());
    return arr;
}

JNIEXPORT void JNICALL FN(setTempo)(JNIEnv*, jobject, jdouble bpm) { engine().setTempo(bpm); }

JNIEXPORT void JNICALL FN(setLoop)(JNIEnv*, jobject, jboolean enabled, jdouble start, jdouble end) {
    engine().setLoop(enabled, start, end);
}

JNIEXPORT void JNICALL FN(setChannelParams)(JNIEnv*, jobject, jint id, jfloat gain, jfloat pan,
                                            jboolean mute, jboolean solo) {
    engine().setChannelParams(id, gain, pan, mute, solo);
}

JNIEXPORT void JNICALL FN(setSidechain)(JNIEnv*, jobject, jint id, jint source, jfloat depth, jfloat release) {
    engine().setSidechain(id, source, depth, release);
}

JNIEXPORT void JNICALL FN(readDucks)(JNIEnv* env, jobject, jintArray ids, jfloatArray out) {
    const jsize n = std::min(env->GetArrayLength(ids), env->GetArrayLength(out));
    std::vector<jint> idv(n);
    env->GetIntArrayRegion(ids, 0, n, idv.data());
    std::vector<float> ducks(n);
    for (jsize i = 0; i < n; ++i) ducks[i] = engine().readDuck(idv[i]);
    env->SetFloatArrayRegion(out, 0, n, ducks.data());
}

JNIEXPORT void JNICALL FN(readPeaks)(JNIEnv* env, jobject, jintArray ids, jfloatArray out) {
    auto idv = ints(env, ids);
    std::vector<float> peaks(idv.size() * 2);
    for (size_t i = 0; i < idv.size(); ++i) engine().readPeak(idv[i], &peaks[i * 2], &peaks[i * 2 + 1]);
    const jsize n = std::min<jsize>(env->GetArrayLength(out), static_cast<jsize>(peaks.size()));
    env->SetFloatArrayRegion(out, 0, n, peaks.data());
}

JNIEXPORT void JNICALL FN(play)(JNIEnv*, jobject) { engine().play(); }

JNIEXPORT void JNICALL FN(stop)(JNIEnv*, jobject) { engine().stop(); }

JNIEXPORT jboolean JNICALL FN(isPlaying)(JNIEnv*, jobject) { return engine().isPlaying(); }

JNIEXPORT void JNICALL FN(setPosition)(JNIEnv*, jobject, jdouble beat) { engine().setPositionBeats(beat); }

JNIEXPORT jdouble JNICALL FN(getPosition)(JNIEnv*, jobject) { return engine().positionBeats(); }

JNIEXPORT void JNICALL FN(preview)(JNIEnv*, jobject, jint id) { engine().preview(id); }

JNIEXPORT void JNICALL FN(stopPreview)(JNIEnv*, jobject) { engine().stopPreview(); }

JNIEXPORT jdouble JNICALL FN(songLengthBeats)(JNIEnv*, jobject) { return engine().songLengthBeats(); }

JNIEXPORT jfloat JNICALL FN(exportProgress)(JNIEnv*, jobject) { return engine().exportProgress(); }

// Writes a WAV file to `fd` (an open, writable file descriptor; ownership
// stays with the caller). bits: 16, 24 or 32 (float).
JNIEXPORT jboolean JNICALL FN(exportWav)(JNIEnv*, jobject, jint fd, jint bits, jdouble tailSeconds) {
    const int own = dup(fd);
    if (own < 0) return JNI_FALSE;
    FILE* f = fdopen(own, "wb");
    if (f == nullptr) {
        close(own);
        return JNI_FALSE;
    }
    pl8::ExportFormat fmt = bits == 16   ? pl8::ExportFormat::Pcm16
                            : bits == 32 ? pl8::ExportFormat::Float32
                                         : pl8::ExportFormat::Pcm24;
    const bool ok = engine().exportWav(f, fmt, tailSeconds);
    return (fclose(f) == 0 && ok) ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
