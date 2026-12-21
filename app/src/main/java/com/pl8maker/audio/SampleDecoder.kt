package com.pl8maker.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max

/** Decoded audio: interleaved floats in -1..1. */
class DecodedAudio(val data: FloatArray, val channels: Int, val sampleRate: Int) {
    val frames: Int get() = data.size / channels
    val seconds: Double get() = frames.toDouble() / sampleRate

    /** Peak level per slice, for drawing a waveform on clips. */
    fun overview(points: Int = 256): FloatArray {
        val out = FloatArray(points)
        if (frames == 0) return out
        val per = max(1, frames / points)
        for (p in 0 until points) {
            var peak = 0f
            val start = p * per
            val end = minOf(frames, start + per)
            for (f in start until end) {
                for (c in 0 until channels) peak = max(peak, abs(data[f * channels + c]))
            }
            out[p] = peak
        }
        return out
    }
}

/**
 * Decodes WAV, AIFF, MP3, FLAC, OGG, AAC/M4A and anything else the phone
 * supports, using Android's built-in decoders.
 */
object SampleDecoder {
    /** Longest sample accepted, to keep memory use sensible (10 minutes). */
    private const val MAX_SECONDS = 600

    fun decode(context: Context, uri: Uri): DecodedAudio {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio found in this file")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)

            val codec = MediaCodec.createDecoderByType(mime)
            // Ask for float output to keep 24-bit and float sources at full quality.
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
            try {
                codec.configure(format, null, null, 0)
            } catch (e: Exception) {
                format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                codec.configure(format, null, null, 0)
            }
            codec.start()

            var out = FloatArray(sampleRate * channels * 4)
            var size = 0
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            val limit = MAX_SECONDS.toLong() * sampleRate * channels

            try {
                while (!outputDone) {
                    if (!inputDone) {
                        val inIndex = codec.dequeueInputBuffer(10_000)
                        if (inIndex >= 0) {
                            val buf = codec.getInputBuffer(inIndex)!!
                            val read = extractor.readSampleData(buf, 0)
                            if (read < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIndex, 0, read, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = codec.outputFormat
                            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                encoding = f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }
                        }
                        outIndex >= 0 -> {
                            val buf = codec.getOutputBuffer(outIndex)!!.order(ByteOrder.LITTLE_ENDIAN)
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            val count = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) info.size / 4 else info.size / 2
                            if (size + count > out.size) out = out.copyOf(max(out.size * 2, size + count))
                            if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                buf.asFloatBuffer().get(out, size, count)
                            } else {
                                val sb = buf.asShortBuffer()
                                for (i in 0 until count) out[size + i] = sb.get(i) / 32768f
                            }
                            size += count
                            codec.releaseOutputBuffer(outIndex, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                            if (size > limit) error("Samples longer than 10 minutes aren't supported yet")
                        }
                    }
                }
            } finally {
                codec.stop()
                codec.release()
            }
            return DecodedAudio(out.copyOf(size - size % channels), channels, sampleRate)
        } finally {
            extractor.release()
        }
    }
}
