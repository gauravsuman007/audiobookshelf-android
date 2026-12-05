package org.abs.model

import kotlin.math.*

/**
 * Continuous high-band generator: the upper speech range is bent into harmonics and only what lands
 * above it is mixed back. It makes no frame-by-frame decisions, so nothing can blink in and out,
 * and it adds no delay. Includes a gentle de-esser.
 */
class SmoothExciter(rate: Int, private val amount: Double, sourceRate: Int) {
    private val top = min(6000.0, sourceRate * 0.42)
    private val low = Biquad.highPass(rate, top * 0.45)
    private val high = Biquad.lowPass(rate, top)
    private val above = listOf(Biquad.highPass(rate, top), Biquad.highPass(rate, top))
    private val ceiling = Biquad.lowPass(rate, min(14_000.0, rate * 0.45))
    private val sibilance = Biquad.bandPass(rate, min(6800.0, rate * 0.4), 1.2)
    private val release = exp(-1.0 / (0.03 * rate))
    private val slow = 1 - exp(-1.0 / (0.01 * rate))
    private var envelope = 0.0
    private var sharp = 0.0
    private var whole = 0.0

    fun process(x: Double): Double {
        val band = high.process(low.process(x))
        // Bend at a steady level and scale back, so quiet speech is treated like loud speech.
        envelope = max(abs(band), envelope * release)
        val n = if (envelope > 1e-5) band / envelope else 0.0
        var made = (abs(n) + n * abs(n)) * envelope
        for (filter in above) made = filter.process(made)
        made = ceiling.process(made)

        val s = sibilance.process(x)
        sharp += (abs(s) - sharp) * slow
        whole += (abs(x) - whole) * slow
        // How far "s" sounds dominate; up to 3 dB is taken off them.
        val excess = if (whole > 1e-5) ((sharp / whole - 0.5) * 2).coerceIn(0.0, 1.0) else 0.0
        return x - 0.35 * excess * s + 0.6 * amount * (1 - 0.5 * excess) * made
    }
}
