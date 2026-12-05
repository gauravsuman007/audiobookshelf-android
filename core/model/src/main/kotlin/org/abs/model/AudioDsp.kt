package org.abs.model

import kotlin.math.*

/** RBJ "Audio EQ Cookbook" biquad, direct form I. One instance per channel. */
class Biquad private constructor(private val b0: Double, private val b1: Double, private val b2: Double, private val a1: Double, private val a2: Double) {
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0

    fun process(x: Double): Double {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x; y2 = y1; y1 = y
        return y
    }

    companion object {
        private fun of(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) = Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)

        fun peaking(rate: Int, freq: Double, gainDb: Double, q: Double = 1.0): Biquad {
            val a = 10.0.pow(gainDb / 40)
            val w = 2 * PI * freq / rate
            val alpha = sin(w) / (2 * q)
            return of(1 + alpha * a, -2 * cos(w), 1 - alpha * a, 1 + alpha / a, -2 * cos(w), 1 - alpha / a)
        }

        /** Raises (or lowers) everything above [freq]. */
        fun highShelf(rate: Int, freq: Double, gainDb: Double): Biquad {
            val a = 10.0.pow(gainDb / 40)
            val w = 2 * PI * freq / rate
            val c = cos(w)
            val k = 2 * sqrt(a) * sin(w) / 2 * sqrt(2.0)
            return of(a * ((a + 1) + (a - 1) * c + k), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - k),
                (a + 1) - (a - 1) * c + k, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - k)
        }

        fun lowPass(rate: Int, freq: Double, q: Double = 0.707): Biquad {
            val w = 2 * PI * freq / rate
            val alpha = sin(w) / (2 * q)
            val c = cos(w)
            return of((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + alpha, -2 * c, 1 - alpha)
        }

        /** Unity gain and no phase shift at [freq], so subtracting it is a clean cut. */
        fun bandPass(rate: Int, freq: Double, q: Double): Biquad {
            val w = 2 * PI * freq / rate
            val alpha = sin(w) / (2 * q)
            return of(alpha, 0.0, -alpha, 1 + alpha, -2 * cos(w), 1 - alpha)
        }

        fun highPass(rate: Int, freq: Double, q: Double = 0.707): Biquad {
            val w = 2 * PI * freq / rate
            val alpha = sin(w) / (2 * q)
            val c = cos(w)
            return of((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + alpha, -2 * c, 1 - alpha)
        }
    }
}

val EQ_BANDS = listOf(60.0, 150.0, 400.0, 1000.0, 2500.0, 6000.0, 12000.0)

/** Gains in dB for [EQ_BANDS], tuned for spoken word. */
enum class EqPreset(val label: String, val gains: List<Float>) {
    FLAT("Off", listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f)),
    CLEAR_VOICE("Clear voice", listOf(-6f, -3f, -1f, 1f, 4f, 2f, 0f)),
    WARM_NARRATOR("Warm narrator", listOf(0f, 3f, 2f, 0f, 0f, -2f, -3f)),
    REDUCE_BOOM("Reduce boom", listOf(-8f, -5f, -2f, 0f, 1f, 1f, 0f)),
    SOFTEN_SIBILANCE("Soften sibilance", listOf(0f, 0f, 0f, 0f, -1f, -6f, -3f)),
    NOISY_PLACES("Noisy places / car", listOf(-10f, -4f, 0f, 3f, 5f, 3f, 0f)),
    BEDTIME("Bedtime", listOf(-2f, 1f, 1f, 0f, -2f, -4f, -6f)),
    SMALL_SPEAKER("Phone speaker", listOf(-12f, -2f, 2f, 2f, 3f, 2f, 0f)),
    CUSTOM("Custom", emptyList()),
}

/**
 * [replication] scales the copied high band and [slope] is its fall-off in dB per octave;
 * [warmthDb], [presenceDb] and [airDb] shape the body, intelligibility and top of the voice.
 */
enum class EnhancerLevel(val label: String, val replication: Double, val slope: Double, val warmthDb: Double, val presenceDb: Double, val airDb: Double) {
    OFF("Off", 0.0, 0.0, 0.0, 0.0, 0.0),
    LOW("Low", 0.22, 14.0, 0.5, 0.0, 0.5),
    MEDIUM("Medium", 0.35, 12.0, 1.0, 0.0, 1.0),
    HIGH("High", 0.55, 9.0, 1.5, 0.5, 2.0),
}

/** How the missing highs are made: copied frame by frame, or generated continuously. */
enum class EnhancerMethod(val label: String) { SPECTRAL("Spectral"), SMOOTH("Smooth") }

data class DspConfig(
    val gains: List<Float> = EqPreset.FLAT.gains, val enhancer: EnhancerLevel = EnhancerLevel.OFF,
    val method: EnhancerMethod = EnhancerMethod.SPECTRAL,
) {
    val isBypass get() = enhancer == EnhancerLevel.OFF && gains.all { it == 0f }
}

/** Low-rate audio is doubled so rebuilt harmonics have somewhere to go. */
fun enhancerUpsamples(inputRate: Int, level: EnhancerLevel) = level != EnhancerLevel.OFF && inputRate <= 24_000

/**
 * Equalizer plus enhancer for interleaved float samples. The enhancer upsamples low-rate audio,
 * replicates the missing high band and adds warmth, presence and air. It estimates what a lossy
 * encoder removed; it cannot restore it. [mayUpsample] is false when the output rate is already
 * fixed, as when switched on mid-book.
 */
class AudioDsp(private val inputRate: Int, private val channels: Int, private val config: DspConfig, mayUpsample: Boolean = true) {
    private val upsample = mayUpsample && enhancerUpsamples(inputRate, config.enhancer)
    val outputRate = if (upsample) inputRate * 2 else inputRate
    private val level = config.enhancer
    private val on = level != EnhancerLevel.OFF

    private val up = Array(if (upsample) channels else 0) { Upsampler2x() }
    private val pair = DoubleArray(2)
    private val replicator = Array(if (on && config.method == EnhancerMethod.SPECTRAL) channels else 0) { BandReplicator(outputRate, level.replication, level.slope, inputRate * 0.47) }
    private val exciter = Array(if (on && config.method == EnhancerMethod.SMOOTH) channels else 0) { SmoothExciter(outputRate, level.replication, inputRate) }
    private val tone = Array(channels) {
        if (!on) emptyList() else listOf(
            Biquad.peaking(outputRate, 180.0, level.warmthDb, 0.8),
            Biquad.peaking(outputRate, 3000.0, level.presenceDb, 0.8),
            Biquad.highShelf(outputRate, min(3000.0, outputRate * 0.15), level.airDb),
        )
    }
    private val eq = Array(channels) {
        EQ_BANDS.zip(config.gains).filter { (f, g) -> g != 0f && f < outputRate * 0.45 }.map { (f, g) -> Biquad.peaking(outputRate, f, g.toDouble()) }
    }
    /** Headroom so that boosts don't clip. */
    private val preamp = 10.0.pow(-(max(0f, config.gains.maxOrNull() ?: 0f) + level.airDb) / 2 / 20.0)

    fun process(input: FloatArray): FloatArray {
        val frames = input.size / channels
        val factor = if (upsample) 2 else 1
        val out = FloatArray(frames * channels * factor)
        for (f in 0 until frames) for (c in 0 until channels) {
            val x = input[f * channels + c].toDouble()
            if (upsample) {
                up[c].process(x, pair)
                out[(f * 2) * channels + c] = shape(c, pair[0])
                out[(f * 2 + 1) * channels + c] = shape(c, pair[1])
            } else out[f * channels + c] = shape(c, x)
        }
        return out
    }

    private fun shape(c: Int, sample: Double): Float {
        var y = sample * preamp
        if (on) {
            y = if (config.method == EnhancerMethod.SPECTRAL) replicator[c].process(y) else exciter[c].process(y)
            for (filter in tone[c]) y = filter.process(y)
        }
        for (filter in eq[c]) y = filter.process(y)
        return limit(y).toFloat()
    }

    private fun limit(y: Double): Double {
        val a = abs(y)
        return if (a <= 0.9) y else sign(y) * (0.9 + 0.1 * tanh((a - 0.9) / 0.1))
    }
}
