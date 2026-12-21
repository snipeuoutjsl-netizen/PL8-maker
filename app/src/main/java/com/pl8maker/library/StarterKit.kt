package com.pl8maker.library

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan
import kotlin.math.tanh
import kotlin.random.Random

/**
 * Generates a small set of EDM sounds on first launch so there is something
 * to make music with before importing your own samples. Everything is
 * synthesised here, so there are no licensing questions.
 */
object StarterKit {
    private const val SR = 48000
    private const val VERSION = 2

    fun ensure(dir: File) {
        val marker = File(dir, ".kit-v$VERSION")
        if (marker.exists()) return
        dir.mkdirs()
        val bpm = 128.0
        val beat = 60.0 / bpm

        write(dir, "Drums/Kick - Punchy.wav", kick(0.45, 160.0, 48.0, 0.035))
        write(dir, "Drums/Kick - Long Tail.wav", kick(0.9, 140.0, 42.0, 0.06))
        write(dir, "Drums/Snare.wav", snare())
        write(dir, "Drums/Clap.wav", clap())
        write(dir, "Drums/Hat - Closed.wav", hat(0.06))
        write(dir, "Drums/Hat - Open.wav", hat(0.35))
        write(dir, "Drums/Ride.wav", ride())
        write(dir, "Drums/Perc - Tom.wav", kick(0.3, 260.0, 160.0, 0.08))

        write(dir, "Bass/Sub 808 - D.wav", sub(36.708, beat * 4))
        write(dir, "Bass/Sub Distorted - D.wav", heavy(BassDesign.subDistorted()))
        write(dir, "Bass/Reese - D.wav", reese(73.416, beat * 4))
        // Heavy dubstep / tearout mids (play them in a Sampler with root note F).
        write(dir, "Bass/Growl Yoi - D.wav", heavy(BassDesign.growlYoi()))
        write(dir, "Bass/Growl Talk - D.wav", heavy(BassDesign.growlTalk()))
        write(dir, "Bass/Tearout Screech - D.wav", heavy(BassDesign.screech()))
        write(dir, "Bass/Metal Bass - D.wav", heavy(BassDesign.metal()))
        write(dir, "Bass/Riddim Wub - D.wav", heavy(BassDesign.riddim()))
        write(dir, "Bass/Reese Tear - D.wav", heavy(BassDesign.reeseTear()))
        write(dir, "Bass/Pluck Bass - D.wav", heavy(BassDesign.pluck()))
        // Earlier kits were in F; the bass sounds are now in D.
        File(dir, "Bass").listFiles { f -> f.name.endsWith(" - F.wav") }?.forEach { it.delete() }

        write(dir, "Synths/Supersaw Chord - Am.wav", supersaw(listOf(220.0, 261.63, 329.63, 440.0), beat * 8))
        write(dir, "Synths/Pluck - C.wav", pluck(listOf(523.25, 659.25, 783.99), 0.5, 3000.0))

        write(dir, "FX/Riser 8 beats.wav", riser(beat * 8, up = true))
        write(dir, "FX/Downlifter 4 beats.wav", riser(beat * 4, up = false))
        write(dir, "FX/Impact.wav", impact())
        marker.writeText("PL8 starter kit $VERSION")
    }

    // ---- Sounds -------------------------------------------------------------

    private fun kick(len: Double, fStart: Double, fEnd: Double, sweep: Double): Stereo {
        val n = (len * SR).toInt()
        val out = FloatArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / SR
            val f = fEnd + (fStart - fEnd) * exp(-t / sweep)
            phase += 2 * PI * f / SR
            val amp = exp(-t / (len * 0.35)) * fade(i, n)
            val click = if (t < 0.004) (1 - t / 0.004) * 0.5 else 0.0
            out[i] = tanh(1.6 * (sin(phase) * amp + click)).toFloat()
        }
        return mono(normalize(out, 0.95f))
    }

    private fun snare(): Stereo {
        val n = (0.32 * SR).toInt()
        val out = FloatArray(n)
        val r = Random(7)
        val bp = Svf(1800.0, 0.8)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / SR
            phase += 2 * PI * (190.0 + 60 * exp(-t / 0.02)) / SR
            val tone = sin(phase) * exp(-t / 0.05) * 0.6
            val noise = bp.band(r.nextDouble(-1.0, 1.0)) * exp(-t / 0.09) * 1.4
            out[i] = tanh((tone + noise) * 1.2).toFloat() * fade(i, n).toFloat()
        }
        return mono(normalize(out, 0.9f))
    }

    private fun clap(): Stereo {
        val n = (0.35 * SR).toInt()
        val l = FloatArray(n)
        val rr = FloatArray(n)
        val rnd = Random(11)
        val bpL = Svf(1300.0, 1.2)
        val bpR = Svf(1400.0, 1.2)
        val bursts = doubleArrayOf(0.0, 0.011, 0.022, 0.034)
        for (i in 0 until n) {
            val t = i.toDouble() / SR
            var env = exp(-(t - 0.034).coerceAtLeast(0.0) / 0.11) * if (t >= 0.034) 1.0 else 0.0
            for (b in bursts.dropLast(1)) if (t >= b && t < b + 0.011) env = max(env, exp(-(t - b) / 0.004))
            l[i] = (bpL.band(rnd.nextDouble(-1.0, 1.0)) * env).toFloat()
            rr[i] = (bpR.band(rnd.nextDouble(-1.0, 1.0)) * env).toFloat()
        }
        return normalize(Stereo(l, rr), 0.9f)
    }

    private fun hat(len: Double): Stereo {
        val n = (len * SR).toInt()
        val l = FloatArray(n)
        val r = FloatArray(n)
        val rnd = Random(3)
        val hpL = Svf(7500.0, 0.7)
        val hpR = Svf(7600.0, 0.7)
        for (i in 0 until n) {
            val t = i.toDouble() / SR
            val env = exp(-t / (len * 0.3)) * fade(i, n)
            l[i] = (hpL.high(rnd.nextDouble(-1.0, 1.0)) * env).toFloat()
            r[i] = (hpR.high(rnd.nextDouble(-1.0, 1.0)) * env).toFloat()
        }
        return normalize(Stereo(l, r), 0.7f)
    }

    private fun ride(): Stereo {
        val n = (1.6 * SR).toInt()
        val l = FloatArray(n)
        val r = FloatArray(n)
        val rnd = Random(5)
        val hp = Svf(6000.0, 0.7)
        val partials = doubleArrayOf(3120.0, 4570.0, 5890.0, 7340.0, 8910.0)
        for (i in 0 until n) {
            val t = i.toDouble() / SR
            var metal = 0.0
            for ((k, f) in partials.withIndex()) metal += sin(2 * PI * f * t + k) / partials.size
            val env = exp(-t / 0.45) * fade(i, n)
            val ping = exp(-t / 0.03)
            val noise = hp.high(rnd.nextDouble(-1.0, 1.0)) * 0.5
            l[i] = ((metal * (0.6 + ping) + noise) * env).toFloat()
            r[i] = ((metal * (0.6 + ping) - noise * 0.3) * env).toFloat()
        }
        return normalize(Stereo(l, r), 0.6f)
    }

    private fun sub(freq: Double, len: Double): Stereo {
        val n = (len * SR).toInt()
        val out = FloatArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / SR
            val f = freq * (1 + 0.6 * exp(-t / 0.03))  // short pitch drop like an 808
            phase += 2 * PI * f / SR
            val env = (1 - exp(-t / 0.002)) * fade(i, n, 0.08)
            out[i] = (tanh(1.3 * sin(phase)) * env).toFloat()
        }
        return mono(normalize(out, 0.9f))
    }

    private fun reese(freq: Double, len: Double): Stereo {
        val n = (len * SR).toInt()
        val l = FloatArray(n)
        val r = FloatArray(n)
        val lpL = Svf(700.0, 0.9)
        val lpR = Svf(700.0, 0.9)
        val ph = DoubleArray(4)
        val det = doubleArrayOf(-0.6, -0.2, 0.25, 0.65)
        for (i in 0 until n) {
            val t = i.toDouble() / SR
            var a = 0.0
            var b = 0.0
            for (k in 0 until 4) {
                val f = freq * 2.0.pow(det[k] * 0.35 / 12)
                ph[k] = (ph[k] + f / SR) % 1.0
                val saw = 2 * ph[k] - 1
                if (k % 2 == 0) a += saw else b += saw
            }
            val cutoff = 500.0 + 350 * sin(2 * PI * 0.5 * t)
            lpL.setCutoff(cutoff)
            lpR.setCutoff(cutoff)
            val env = (1 - exp(-t / 0.005)) * fade(i, n, 0.1)
            l[i] = (tanh(lpL.low(a + b * 0.5)) * env).toFloat()
            r[i] = (tanh(lpR.low(b + a * 0.5)) * env).toFloat()
        }
        return normalize(Stereo(l, r), 0.85f)
    }

    private fun pluck(freqs: List<Double>, len: Double, bright: Double): Stereo {
        val n = (len * SR).toInt()
        val l = FloatArray(n)
        val r = FloatArray(n)
        val lpL = Svf(bright, 1.0)
        val lpR = Svf(bright, 1.0)
        val ph = DoubleArray(freqs.size * 2)
        for (i in 0 until n) {
            val t = i.toDouble() / SR
            var a = 0.0
            var b = 0.0
            for ((k, f) in freqs.withIndex()) {
                ph[2 * k] = (ph[2 * k] + f * 1.003 / SR) % 1.0
                ph[2 * k + 1] = (ph[2 * k + 1] + f * 0.997 / SR) % 1.0
                a += 2 * ph[2 * k] - 1
                b += 2 * ph[2 * k + 1] - 1
            }
            val cutoff = 150 + bright * exp(-t / 0.08)
            lpL.setCutoff(cutoff)
            lpR.setCutoff(cutoff)
            val env = exp(-t / (len * 0.35)) * fade(i, n)
            l[i] = (lpL.low(a) * env).toFloat()
            r[i] = (lpR.low(b) * env).toFloat()
        }
        return normalize(Stereo(l, r), 0.8f)
    }

    private fun supersaw(freqs: List<Double>, len: Double): Stereo {
        val n = (len * SR).toInt()
        val l = FloatArray(n)
        val r = FloatArray(n)
        val voices = 7
        val spread = doubleArrayOf(-0.11, -0.065, -0.03, 0.0, 0.03, 0.065, 0.11)  // semitones
        val ph = Array(freqs.size * voices) { Random(it).nextDouble() }
        val lpL = Svf(5000.0, 0.7)
        val lpR = Svf(5000.0, 0.7)
        for (i in 0 until n) {
            val t = i.toDouble() / SR
            var a = 0.0
            var b = 0.0
            for ((k, f) in freqs.withIndex()) {
                for (v in 0 until voices) {
                    val idx = k * voices + v
                    ph[idx] = (ph[idx] + f * 2.0.pow(spread[v] / 12) / SR) % 1.0
                    val saw = 2 * ph[idx] - 1
                    val pan = v.toDouble() / (voices - 1)
                    a += saw * (1 - pan)
                    b += saw * pan
                }
            }
            val env = (1 - exp(-t / 0.03)) * fade(i, n, 0.4)
            l[i] = (lpL.low(a) * env).toFloat()
            r[i] = (lpR.low(b) * env).toFloat()
        }
        return normalize(Stereo(l, r), 0.8f)
    }

    private fun riser(len: Double, up: Boolean): Stereo {
        val n = (len * SR).toInt()
        val l = FloatArray(n)
        val r = FloatArray(n)
        val rnd = Random(21)
        val bpL = Svf(500.0, 2.0)
        val bpR = Svf(500.0, 2.0)
        for (i in 0 until n) {
            val x = i.toDouble() / n
            val p = if (up) x else 1 - x
            val f = 200.0 * 40.0.pow(p)
            bpL.setCutoff(f)
            bpR.setCutoff(f * 1.05)
            val env = (if (up) x * x else (1 - x) * (1 - x)) * fade(i, n, 0.02)
            l[i] = (bpL.band(rnd.nextDouble(-1.0, 1.0)) * env).toFloat()
            r[i] = (bpR.band(rnd.nextDouble(-1.0, 1.0)) * env).toFloat()
        }
        return normalize(Stereo(l, r), 0.8f)
    }

    private fun impact(): Stereo {
        val n = (2.5 * SR).toInt()
        val l = FloatArray(n)
        val r = FloatArray(n)
        val rnd = Random(9)
        val lp = Svf(3000.0, 0.7)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / SR
            phase += 2 * PI * (35 + 80 * exp(-t / 0.08)) / SR
            val boom = sin(phase) * exp(-t / 0.7)
            lp.setCutoff(200 + 4000 * exp(-t / 0.3))
            val noise = lp.low(rnd.nextDouble(-1.0, 1.0)) * exp(-t / 0.5) * 0.6
            val env = fade(i, n)
            l[i] = (tanh(1.5 * (boom + noise)) * env).toFloat()
            r[i] = (tanh(1.5 * (boom - noise * 0.6)) * env).toFloat()
        }
        return normalize(Stereo(l, r), 0.95f)
    }

    // ---- Helpers ------------------------------------------------------------

    private class Stereo(val l: FloatArray, val r: FloatArray)

    private fun heavy(s: BassDesign.Stereo): Stereo {
        val l = FloatArray(s.l.size) { s.l[it].toFloat() }
        val r = FloatArray(s.r.size) { s.r[it].toFloat() }
        return Stereo(l, r)
    }

    private fun mono(x: FloatArray) = Stereo(x, x)

    /** Short fade-out at the end so nothing clicks. */
    private fun fade(i: Int, n: Int, seconds: Double = 0.01): Double {
        val len = (seconds * SR).toInt().coerceAtLeast(1)
        val left = n - i
        return if (left < len) left.toDouble() / len else 1.0
    }

    private fun normalize(x: FloatArray, target: Float): FloatArray {
        var peak = 1e-9f
        for (v in x) peak = max(peak, abs(v))
        val g = target / peak
        for (i in x.indices) x[i] *= g
        return x
    }

    private fun normalize(s: Stereo, target: Float): Stereo {
        var peak = 1e-9f
        for (v in s.l) peak = max(peak, abs(v))
        for (v in s.r) peak = max(peak, abs(v))
        val g = target / peak
        for (i in s.l.indices) s.l[i] *= g
        if (s.r !== s.l) for (i in s.r.indices) s.r[i] *= g
        return s
    }

    /** Chamberlin-style state-variable filter (TPT form, stable at all cutoffs). */
    private class Svf(cutoff: Double, private val q: Double) {
        private var g = 0.0
        private var k = 1.0 / q
        private var a1 = 0.0
        private var a2 = 0.0
        private var a3 = 0.0
        private var ic1 = 0.0
        private var ic2 = 0.0
        private var lp = 0.0
        private var bp = 0.0
        private var hp = 0.0

        init {
            setCutoff(cutoff)
        }

        fun setCutoff(f: Double) {
            g = tan(PI * f.coerceIn(20.0, SR * 0.45) / SR)
            k = 1.0 / q
            a1 = 1 / (1 + g * (g + k))
            a2 = g * a1
            a3 = g * a2
        }

        private fun tick(x: Double) {
            val v3 = x - ic2
            val v1 = a1 * ic1 + a2 * v3
            val v2 = ic2 + a2 * ic1 + a3 * v3
            ic1 = 2 * v1 - ic1
            ic2 = 2 * v2 - ic2
            lp = v2
            bp = v1
            hp = x - k * v1 - v2
        }

        fun low(x: Double): Double { tick(x); return lp }
        fun band(x: Double): Double { tick(x); return bp }
        fun high(x: Double): Double { tick(x); return hp }
    }

    private fun write(dir: File, path: String, s: Stereo) {
        val f = File(dir, path)
        f.parentFile?.mkdirs()
        val stereo = s.r !== s.l
        val channels = if (stereo) 2 else 1
        val frames = s.l.size
        val dataBytes = frames * channels * 3
        val b = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort())
        b.putInt(SR).putInt(SR * channels * 3).putShort((channels * 3).toShort()).putShort(24)
        b.put("data".toByteArray()).putInt(dataBytes)
        fun put24(v: Float) {
            val x = (v.coerceIn(-1f, 1f) * 8388607f).toInt()
            b.put((x and 0xff).toByte()).put(((x shr 8) and 0xff).toByte()).put(((x shr 16) and 0xff).toByte())
        }
        for (i in 0 until frames) {
            put24(s.l[i])
            if (stereo) put24(s.r[i])
        }
        FileOutputStream(f).use { it.write(b.array()) }
    }
}
