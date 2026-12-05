package org.abs.model

import kotlin.math.*

/** In-place radix-2 FFT for a power-of-two size. */
class Fft(private val n: Int) {
    private val cosines = DoubleArray(n / 2) { cos(2 * PI * it / n) }
    private val sines = DoubleArray(n / 2) { sin(2 * PI * it / n) }

    fun transform(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) { re[i] = re[j].also { re[j] = re[i] }; im[i] = im[j].also { im[j] = im[i] } }
        }
        var size = 2
        while (size <= n) {
            val step = n / size
            for (start in 0 until n step size) for (k in 0 until size / 2) {
                val wr = cosines[k * step]
                val wi = if (inverse) sines[k * step] else -sines[k * step]
                val a = start + k
                val b = a + size / 2
                val tr = re[b] * wr - im[b] * wi
                val ti = re[b] * wi + im[b] * wr
                re[b] = re[a] - tr; im[b] = im[a] - ti
                re[a] += tr; im[a] += ti
            }
            size *= 2
        }
        if (inverse) for (i in 0 until n) { re[i] /= n.toDouble(); im[i] /= n.toDouble() }
    }
}

/** Doubles the sample rate with a windowed-sinc interpolator, so no mirror images are added. */
class Upsampler2x {
    private val taps = DoubleArray(TAPS) { i ->
        val x = i - TAPS / 2 + 0.5
        val window = 0.42 - 0.5 * cos(2 * PI * (i + 0.5) / TAPS) + 0.08 * cos(4 * PI * (i + 0.5) / TAPS)
        sin(PI * x) / (PI * x) * window
    }.also { t -> val sum = t.sum(); for (i in t.indices) t[i] /= sum }
    private val history = DoubleArray(TAPS)
    private var at = 0

    /** Writes the original sample (delayed) and the one half way to the next into [out]. */
    fun process(x: Double, out: DoubleArray) {
        history[at] = x
        at = (at + 1) % TAPS
        // history[at] is now the oldest sample.
        out[0] = history[(at + TAPS / 2 - 1) % TAPS]
        var mid = 0.0
        for (i in 0 until TAPS) mid += taps[i] * history[(at + i) % TAPS]
        out[1] = mid
    }

    private companion object { const val TAPS = 32 }
}

/**
 * Spectral band replication. Lossy and low-rate audio stops at some frequency; this copies the
 * octave below that point above it, scaled to continue the spectrum's natural fall-off. Works on
 * overlapping short frames, one instance per channel, and delays the signal by one frame.
 */
class BandReplicator(private val rate: Int, private val amount: Double, private val slopeDbPerOctave: Double, sourceLimitHz: Double) {
    private val n = if (rate >= 32_000) 1024 else 512
    private val hop = n / 4
    private val fft = Fft(n)
    private val window = DoubleArray(n) { 0.5 - 0.5 * cos(2 * PI * it / n) }
    private val input = DoubleArray(n)
    private val output = DoubleArray(n)
    private val ready = DoubleArray(hop)
    private val re = DoubleArray(n)
    private val im = DoubleArray(n)
    private val magnitude = DoubleArray(n / 2 + 1)
    private var filled = 0

    private fun bin(hz: Double) = (hz * n / rate).toInt()
    private val lowest = bin(min(3000.0, rate * 0.2))
    private val highest = bin(min(min(sourceLimitHz, 16_000.0), rate * 0.45))
    private val top = bin(min(20_000.0, rate * 0.48))
    private var cutoff = highest.toDouble()
    private var join = 0.5
    private var ease = 1.0
    private val earlier = DoubleArray(n / 2 + 1)
    /** Copies are taken from the octave below this fixed point; shifts of 4n bins keep phase steady. */
    private val reference = bin(min(min(sourceLimitHz, 8_000.0), rate * 0.45))
    private val width = max(4, reference / 2 / 4 * 4)
    private val gains = DoubleArray(n / 2 + 1)
    private val sourceRe = DoubleArray(n / 2 + 1)
    private val sourceIm = DoubleArray(n / 2 + 1)
    private val sums = DoubleArray(n / 2 + 2)

    val delay get() = n

    fun process(x: Double): Double {
        input[n - hop + filled] = x
        val y = ready[filled]
        if (++filled == hop) { frame(); filled = 0 }
        return y
    }

    private fun frame() {
        for (i in 0 until n) { re[i] = input[i] * window[i]; im[i] = 0.0 }
        input.copyInto(input, 0, hop, n)
        fft.transform(re, im, false)
        replicate()
        fft.transform(re, im, true)
        // Hann applied twice at 75% overlap sums to 1.5.
        for (i in 0 until n) output[i] += re[i] * window[i] / 1.5
        output.copyInto(ready, 0, 0, hop)
        output.copyInto(output, 0, hop, n)
        output.fill(0.0, n - hop, n)
    }

    private fun mean(from: Int, to: Int): Double {
        var sum = 0.0
        for (k in from until to) sum += magnitude[k]
        return sum / max(1, to - from)
    }

    private fun replicate() {
        var peak = 0.0
        for (k in 0..n / 2) { magnitude[k] = hypot(re[k], im[k]); peak = max(peak, magnitude[k]) }
        if (peak < 1e-4) { gains.fill(0.0); return }
        // Where the content ends: the highest bin still within 60 dB of the loudest one.
        var edge = highest
        while (edge > lowest && magnitude[edge] < peak * 1e-3) edge--
        cutoff += (edge - cutoff) * 0.03
        val c = cutoff.toInt().coerceIn(lowest, highest)

        for (k in 0..n / 2) { sourceRe[k] = re[k]; sourceIm[k] = im[k] }
        sums[0] = 0.0
        for (k in 0..n / 2) sums[k + 1] = sums[k] + magnitude[k]
        fun around(k: Int): Double {
            val a = max(0, k - SPREAD)
            val b = min(n / 2 + 1, k + SPREAD + 1)
            return (sums[b] - sums[a]) / (b - a)
        }
        val body = mean(reference - width, reference)
        if (body <= 0.0) return
        join += ((mean(max(1, c - width / 4), c) / body).coerceIn(0.2, 1.0) - join) * 0.1

        soften()
        for (k in lowest until min(top, n / 2)) {
            // Each target bin always copies the same source bin; only its level changes. A moving
            // mapping makes tones blink in and out, which is heard as chirping.
            val from = if (k < reference) k - width else reference - width + (k - reference) % width
            if (from < 1) continue
            val weight = ((k - c).toDouble() / RAMP).coerceIn(0.0, 1.0)
            // Isolated peaks are turned down towards their surroundings so they do not whistle.
            // So are blips that were not there a moment ago, which is how low-bitrate coding chirps.
            val steady = min(1.2 * around(from), 1.5 * earlier[from])
            val tame = if (magnitude[from] > 0) min(1.0, steady / magnitude[from]) else 0.0
            val fall = 10.0.pow(-slopeDbPerOctave * log2(max(1.0, k.toDouble() / c)) / 20)
            gains[k] += (amount * join * fall * weight * tame - gains[k]) * 0.25
            re[k] += gains[k] * sourceRe[from]
            im[k] += gains[k] * sourceIm[from]
            re[n - k] = re[k]
            im[n - k] = -im[k]
        }
        magnitude.copyInto(earlier)
    }

    /** De-esser: turns sharp "s" sounds down a little, the main source of listening fatigue. */
    private fun soften() {
        val from = bin(5000.0)
        val to = min(bin(9000.0), n / 2)
        if (to <= from) return
        val ratio = mean(from, to) / max(1e-9, mean(bin(1000.0), from))
        val wanted = if (ratio > SIBILANT) max(0.7, sqrt(SIBILANT / ratio)) else 1.0
        // Quick to act, slower to let go.
        ease += (wanted - ease) * if (wanted < ease) 0.6 else 0.15
        if (ease > 0.999) return
        for (k in from until to) {
            re[k] *= ease; im[k] *= ease
            re[n - k] = re[k]; im[n - k] = -im[k]
        }
    }

    private companion object { const val RAMP = 12.0; const val SPREAD = 6; const val SIBILANT = 0.6 }
}
