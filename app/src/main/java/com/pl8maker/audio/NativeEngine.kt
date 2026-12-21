package com.pl8maker.audio

/** Thin binding to the C++ engine (engine/ and app/src/main/cpp/). */
object NativeEngine {
    init {
        System.loadLibrary("pl8engine")
    }

    external fun startAudio(): Boolean
    external fun stopAudio()
    external fun outputInfo(): String

    /** [data] is interleaved PCM in -1..1 at [sampleRate]. */
    external fun loadSample(id: Int, data: FloatArray, channels: Int, sampleRate: Int)
    external fun removeSample(id: Int)

    /** Parents must come before their children; Master (id 0) has parent -1. */
    external fun setChannels(ids: IntArray, parents: IntArray)
    external fun setClips(channelIds: IntArray, sampleIds: IntArray, startBeats: DoubleArray, gains: FloatArray)
    external fun setTempo(bpm: Double)
    external fun setLoop(enabled: Boolean, startBeat: Double, endBeat: Double)
    external fun setChannelParams(id: Int, gain: Float, pan: Float, mute: Boolean, solo: Boolean)

    /** Fills [out] with left/right peaks (since the last call) for each id. */
    external fun readPeaks(ids: IntArray, out: FloatArray)

    external fun play()
    external fun stop()
    external fun isPlaying(): Boolean
    external fun setPosition(beat: Double)
    external fun getPosition(): Double

    external fun preview(sampleId: Int)
    external fun stopPreview()

    external fun songLengthBeats(): Double
    external fun exportProgress(): Float

    /** Writes the song as WAV to an open file descriptor. [bits]: 16, 24 or 32 (float). */
    external fun exportWav(fd: Int, bits: Int, tailSeconds: Double): Boolean
}
