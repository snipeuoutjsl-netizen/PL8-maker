package com.pl8maker.library

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan
import kotlin.math.tanh

/**
 * Heavy dubstep / tearout bass sounds for the starter kit, built from the
 * usual ingredients: FM, vowel (formant) filters, comb filters, wavefolding,
 * bitcrushing, stacked distortion and OTT-style multiband compression.
 *
 * Each sound is one sustained note with movement inside it, so it can be
 * played across the keyboard in the Sampler. All are pitched to D:
the sub sounds sit on D1, the mid basses on D2 so they layer over a sub.
 */
internal object BassDesign {
    const val SR = 48000.0
    const val D1 = 36.708  // D1: sub register
    const val D2 = 73.416  // D2: where growls sit

    class Stereo(val l: DoubleArray, val r: DoubleArray)

    // ---- Recipes ------------------------------------------------------------

    /** Classic "yoi" growl: FM'd saw + square through a sweeping vowel filter. */
    fun growlYoi(seconds: Double = 1.6) = render(seconds, push = 12.0) { t, i, st ->
        val lfo = phaseOf(t, 3.0)                      // three vowel sweeps a second
        val vowel = vowelPath(lfo, "UOI")              // y-o-i
        val fmIndex = 1.5 + 2.5 * shape(lfo)
        val x = st.fm(D2, 2.0, fmIndex) * 0.7 + st.saw(D2) * 0.6 + st.square(D2 * 1.003) * 0.4
        val talk = st.formant.process(x, vowel) * 3.0 + x * 0.25
        st.voiceChain(talk, drive = 5.0, fold = 1.6, i = i)
    }

    /** Talking "wah-oh" growl: slower vowel movement, thicker and darker. */
    fun growlTalk(seconds: Double = 1.6) = render(seconds, push = 12.0) { t, i, st ->
        val lfo = phaseOf(t, 1.9)
        val vowel = vowelPath(lfo, "AOUA")
        val x = st.saw(D2) * 0.8 + st.saw(D2 * 1.007) * 0.6 + st.fm(D2, 1.0, 2.0 + 3.0 * shape(lfo)) * 0.5
        val talk = st.formant.process(x, vowel) * 3.2 + x * 0.2
        st.voiceChain(talk, drive = 4.0, fold = 1.3, i = i)
    }

    /** Tearout screech: high-ratio FM through a swept comb, clipped and crushed. */
    fun screech(seconds: Double = 1.4) = render(seconds, push = 8.0) { t, i, st ->
        val lfo = phaseOf(t, 4.0)
        val x = st.fm(D2 * 2, 3.5, 4.0 + 6.0 * shape(lfo)) + st.saw(D2) * 0.3
        val comb = st.comb.process(x, delaySamples = SR / (D2 * (2.0 + 6.0 * shape(lfo))), feedback = 0.88)
        val crushed = crush(hardClip(comb * 3.0), bits = 9, hold = 2, st = st)
        st.voiceChain(crushed, drive = 3.0, fold = 0.0, i = i, highpass = 160.0)
    }

    /** Metallic bass: ring-modulated saw through a resonant comb, wavefolded. */
    fun metal(seconds: Double = 1.4) = render(seconds, push = 8.0) { t, i, st ->
        val lfo = phaseOf(t, 2.5)
        val ring = st.saw(D2) * st.sine(D2 * (3.0 + 2.3 * shape(lfo)))
        val comb = st.comb.process(ring + st.square(D2) * 0.3, delaySamples = SR / (D2 * 3.0), feedback = 0.9)
        st.voiceChain(comb, drive = 3.0, fold = 2.2, i = i)
    }

    /** Riddim wub: square bass through a pumping resonant low-pass, triplet feel. */
    fun riddim(seconds: Double = 1.6) = render(seconds, push = 7.0) { t, i, st ->
        val gate = phaseOf(t, 6.0)                     // fast wobble
        val cutoff = 300.0 + 3800.0 * (1.0 - gate).pow(1.5)
        st.filter.setCutoff(cutoff)
        val x = st.square(D2) + st.saw(D2 * 1.005) * 0.6
        val wub = st.filter.low(x) * 2.5
        st.voiceChain(wub, drive = 6.0, fold = 1.1, i = i, highpass = 110.0)
    }

    /** Distorted reese: detuned saws with a moving notch, torn up by distortion. */
    fun reeseTear(seconds: Double = 2.0) = render(seconds, push = 8.0) { t, i, st ->
        val x = st.saw(D2 * 0.993) + st.saw(D2 * 1.007) + st.saw(D2 * 0.5 * 1.002) * 0.6
        st.filter.setCutoff(500.0 + 1800.0 * (0.5 + 0.5 * sin(2 * PI * 0.7 * t)))
        val notched = x - st.filter.band(x) * 1.6     // swept notch: phaser-like movement
        st.voiceChain(notched * 0.6, drive = 4.5, fold = 1.0, i = i)
    }

    /** Pluck bass: a hard FM hit that snaps shut, then distortion. */
    fun pluck(seconds: Double = 0.55) = render(seconds, push = 6.0) { t, i, st ->
        val env = exp(-t / 0.14)
        st.filter.setCutoff(250.0 + 9000.0 * exp(-t / 0.06))   // filter snaps shut
        val x = st.fm(D2, 1.0, 1.0 + 7.0 * exp(-t / 0.08)) + st.saw(D2) * 0.6 + st.square(D2 * 2) * 0.3
        st.voiceChain(st.filter.low(x) * 1.5, drive = 5.0, fold = 1.2, i = i, highpass = 110.0) * env
    }

    /** Sub with saturation, so it is heard on small speakers too. */
    fun subDistorted(seconds: Double = 2.0) = render(seconds, mono = true) { t, _, st ->
        val x = st.sine(D1 * (1 + 0.5 * exp(-t / 0.025)))
        val env = (1 - exp(-t / 0.003))
        // Uneven drive adds 2nd and 3rd harmonics (73 and 110 Hz), which phones can play.
        val y = tanh(4.5 * x + 0.35) - tanh(0.35)
        st.filter.setCutoff(900.0)
        st.filter.low(y) * env
    }

    // ---- Building blocks ----------------------------------------------------

    /** Oscillator, filter and effect state for one channel of a sound. */
    class Voice(seed: Int) {
        private val phases = DoubleArray(8) { ((seed * 7919 + it * 104729) % 1000) / 1000.0 }
        private var slot = 0
        val formant = Formant()
        val comb = Comb()
        val filter = Tpt(500.0, 2.5)
        private val hp1 = Tpt(90.0, 0.7)
        private val hp2 = Tpt(90.0, 0.7)
        private val ott = Ott()
        private val dc = Tpt(20.0, 0.7)
        var holdCount = 0
        var held = 0.0

        fun begin() { slot = 0 }

        private fun advance(freq: Double): Pair<Double, Double> {
            val s = slot++
            val dt = freq / SR
            val t = phases[s]
            phases[s] = (t + dt) % 1.0
            return t to dt
        }

        /** Band-limited (polyBLEP) saw: no harsh aliasing on high harmonics. */
        fun saw(freq: Double): Double {
            val (t, dt) = advance(freq)
            return 2 * t - 1 - blep(t, dt)
        }

        fun square(freq: Double): Double {
            val (t, dt) = advance(freq)
            return (if (t < 0.5) 1.0 else -1.0) + blep(t, dt) - blep((t + 0.5) % 1.0, dt)
        }

        fun sine(freq: Double): Double = sin(2 * PI * advance(freq).first)

        /** Two-operator FM: carrier at [freq], modulator at [freq] * [ratio]. */
        fun fm(freq: Double, ratio: Double, index: Double): Double {
            val mod = sin(2 * PI * advance(freq * ratio).first)
            return sin(2 * PI * advance(freq).first + index * mod)
        }

        /** Distortion stack, clean-up filters and OTT, shared by every growl. */
        @Suppress("UNUSED_PARAMETER")
        fun voiceChain(x: Double, drive: Double, fold: Double, i: Int, highpass: Double = 90.0): Double {
            var y = tanh(drive * x)
            if (fold > 0) y = sin(fold * PI / 2 * y)    // wavefolder: adds gnarly upper harmonics
            y = tanh(1.8 * y)
            hp1.setCutoff(highpass)
            hp2.setCutoff(highpass)
            y = hp2.high(hp1.high(y))                    // leave the low end to the sub
            y = ott.process(y)
            y -= dc.low(y)
            return y
        }
    }

    private fun blep(t: Double, dt: Double): Double = when {
        t < dt -> { val x = t / dt; x + x - x * x - 1 }
        t > 1 - dt -> { val x = (t - 1) / dt; x * x + x + x + 1 }
        else -> 0.0
    }

    /** Topology-preserving state-variable filter: stable while being swept fast. */
    class Tpt(cutoff: Double, private val q: Double) {
        private var a1 = 0.0
        private var a2 = 0.0
        private var a3 = 0.0
        private var k = 1.0 / q
        private var ic1 = 0.0
        private var ic2 = 0.0
        private var lp = 0.0
        private var bp = 0.0
        private var hp = 0.0

        init { setCutoff(cutoff) }

        fun setCutoff(f: Double) {
            val g = tan(PI * f.coerceIn(20.0, SR * 0.45) / SR)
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

    /** Three band-passes at a vowel's formants: makes a bass "say" a vowel. */
    class Formant {
        private val bands = Array(3) { Tpt(500.0, 9.0) }
        private val gains = doubleArrayOf(1.0, 0.7, 0.45)

        fun process(x: Double, f: DoubleArray): Double {
            var y = 0.0
            for (b in 0 until 3) {
                bands[b].setCutoff(f[b])
                y += bands[b].band(x) * gains[b]
            }
            return y
        }
    }

    /** Feedback comb filter: metallic, resonant ringing at a pitch. */
    class Comb {
        private val buf = DoubleArray(8192)
        private var w = 0

        fun process(x: Double, delaySamples: Double, feedback: Double): Double {
            val d = delaySamples.coerceIn(2.0, buf.size - 2.0)
            var r = w - d
            if (r < 0) r += buf.size
            val i0 = floor(r).toInt()
            val frac = r - i0
            val delayed = buf[i0 % buf.size] * (1 - frac) + buf[(i0 + 1) % buf.size] * frac
            val y = x + feedback * tanh(delayed)
            buf[w] = y
            w = (w + 1) % buf.size
            return y * (1 - feedback * 0.7)
        }
    }

    /**
     * OTT-style multiband compression: each of three bands is pushed toward
     * the same level, louder parts down and quiet detail up. This is what
     * makes heavy bass sound dense and "in your face".
     */
    class Ott {
        private val lowSplit = Tpt(120.0, 0.7)
        private val highSplit = Tpt(2500.0, 0.7)
        private val env = DoubleArray(3)
        private val attack = 1 - exp(-1.0 / (0.002 * SR))
        private val release = 1 - exp(-1.0 / (0.06 * SR))

        fun process(x: Double): Double {
            val low = lowSplit.low(x)
            val rest = x - low
            val high = highSplit.high(rest)
            val mid = rest - high
            val bandsIn = doubleArrayOf(low, mid, high)
            val targets = doubleArrayOf(0.5, 0.55, 0.35)
            var out = 0.0
            for (b in 0 until 3) {
                val level = abs(bandsIn[b])
                env[b] += (level - env[b]) * (if (level > env[b]) attack else release)
                val gain = (targets[b] / max(env[b], 1e-4)).pow(0.7).coerceIn(0.2, 6.0)
                out += bandsIn[b] * gain
            }
            return tanh(out)
        }
    }

    private fun hardClip(x: Double) = x.coerceIn(-1.0, 1.0)

    /** Clipper with a short, rounded knee: loud and dense without harsh fizz. */
    private fun clip(x: Double): Double = x / (1 + abs(x).pow(4)).pow(0.25)

    /** Bitcrush + sample-rate reduction: digital grit. */
    private fun crush(x: Double, bits: Int, hold: Int, st: Voice): Double {
        if (st.holdCount <= 0) {
            val steps = 2.0.pow(bits - 1)
            st.held = floor(x * steps + 0.5) / steps
            st.holdCount = hold
        }
        st.holdCount--
        return st.held
    }

    // ---- Movement helpers ---------------------------------------------------

    private fun phaseOf(t: Double, rate: Double) = (t * rate) % 1.0

    /** Rises then falls once per cycle, with a quick start like a plucked filter. */
    private fun shape(phase: Double) = sin(PI * phase).pow(0.6)

    private val vowels = mapOf(
        'A' to doubleArrayOf(800.0, 1150.0, 2900.0),
        'E' to doubleArrayOf(400.0, 1700.0, 2600.0),
        'I' to doubleArrayOf(300.0, 2200.0, 3000.0),
        'O' to doubleArrayOf(450.0, 800.0, 2830.0),
        'U' to doubleArrayOf(325.0, 700.0, 2530.0),
    )

    /** Formant frequencies moving smoothly through [path] over one cycle. */
    private fun vowelPath(phase: Double, path: String): DoubleArray {
        val pos = phase * (path.length - 1)
        val i = pos.toInt().coerceAtMost(path.length - 2)
        val f = pos - i
        val a = vowels.getValue(path[i])
        val b = vowels.getValue(path[i + 1])
        val s = f * f * (3 - 2 * f)
        return DoubleArray(3) { a[it] * (b[it] / a[it]).pow(s) }
    }

    // ---- Rendering ----------------------------------------------------------

    /**
     * Renders a sound. The right side is a slightly different take; only its
     * difference above 250 Hz is kept, so the low end stays mono and solid.
     * [push] drives the result into a clipper by that many dB, which flattens
     * the peaks the way a heavy bass is mastered.
     */
    private fun render(seconds: Double, mono: Boolean = false, push: Double = 0.0, fn: (Double, Int, Voice) -> Double): Stereo {
        val n = (seconds * SR).toInt()
        val l = DoubleArray(n)
        val r = DoubleArray(n)
        val vl = Voice(1)
        val vr = Voice(2)
        for (i in 0 until n) {
            val t = i / SR
            vl.begin()
            l[i] = fn(t, i, vl)
            if (!mono) {
                vr.begin()
                r[i] = fn(t + 0.0007, i, vr)   // tiny offset: stereo width, mono-safe
            }
        }
        if (mono) l.copyInto(r) else {
            val s1 = Tpt(250.0, 0.7)
            val s2 = Tpt(250.0, 0.7)
            for (i in 0 until n) {
                val mid = (l[i] + r[i]) * 0.5
                val side = s2.high(s1.high((l[i] - r[i]) * 0.5)) * 0.7
                l[i] = mid + side
                r[i] = mid - side
            }
        }
        if (push > 0) {
            var pk = 1e-9
            for (i in 0 until n) pk = max(pk, max(abs(l[i]), abs(r[i])))
            val g = 10.0.pow(push / 20) / pk
            for (i in 0 until n) {
                l[i] = clip(l[i] * g)
                r[i] = clip(r[i] * g)
            }
        }
        // Click-free start and end.
        val fadeIn = (0.002 * SR).toInt()
        val fadeOut = (0.03 * SR).toInt()
        for (i in 0 until n) {
            val g = minOf(1.0, i.toDouble() / fadeIn, (n - i).toDouble() / fadeOut)
            l[i] *= g
            r[i] *= g
        }
        // Normalise to -0.5 dBFS.
        var peak = 1e-9
        for (i in 0 until n) peak = max(peak, max(abs(l[i]), abs(r[i])))
        val gain = 0.944 / peak
        for (i in 0 until n) {
            l[i] *= gain
            r[i] *= gain
        }
        return Stereo(l, r)
    }
}
