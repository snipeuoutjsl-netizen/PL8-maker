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

JNIEXPORT void JNICALL FN(setTempo)(JNIEnv*, jobject, jdouble bpm) { engine().setTempo(bpm); }

JNIEXPORT void JNICALL FN(setLoop)(JNIEnv*, jobject, jboolean enabled, jdouble start, jdouble end) {
    engine().setLoop(enabled, start, end);
}

JNIEXPORT void JNICALL FN(setChannelParams)(JNIEnv*, jobject, jint id, jfloat gain, jfloat pan,
                                            jboolean mute, jboolean solo) {
    engine().setChannelParams(id, gain, pan, mute, solo);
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
