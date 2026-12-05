package org.abs.model

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class AudioDspTest {
    private fun sine(rate: Int, freq: Double, amp: Double = 0.25) = FloatArray(rate) { (amp * sin(2 * PI * freq * it / rate)).toFloat() }
    /** Goertzel amplitude at [freq], skipping the filter settling time. */
    private fun level(x: FloatArray, rate: Int, freq: Double): Double {
        val from = x.size / 2
        var re = 0.0; var im = 0.0
        for (i in from until x.size) { re += x[i] * cos(2 * PI * freq * i / rate); im += x[i] * sin(2 * PI * freq * i / rate) }
        return 2 * sqrt(re * re + im * im) / (x.size - from)
    }
    private fun db(a: Double, b: Double) = 20 * log10(a / b)

    @Test fun flatIsTransparent() {
        val x = sine(44100, 1000.0)
        assertTrue(DspConfig().isBypass)
        assertArrayEquals(x, AudioDsp(44100, 1, DspConfig()).process(x), 1e-6f)
    }

    @Test fun bandBoostAndCutAreApplied() {
        val gains = listOf(0f, 0f, 0f, 0f, -12f, 0f, 0f)
        val out = AudioDsp(44100, 1, DspConfig(gains)).process(sine(44100, 2500.0))
        assertEquals(-12.0, db(level(out, 44100, 2500.0), 0.25), 0.5)
    }

    @Test fun clearVoiceFavoursSpeechOverRumble() {
        val c = DspConfig(EqPreset.CLEAR_VOICE.gains)
        val low = level(AudioDsp(44100, 1, c).process(sine(44100, 60.0)), 44100, 60.0)
        val speech = level(AudioDsp(44100, 1, c).process(sine(44100, 2500.0)), 44100, 2500.0)
        assertTrue(db(speech, low) > 7)
    }

    @Test fun everyPresetIsCompleteAndNeverClips() {
        EqPreset.entries.filter { it != EqPreset.CUSTOM }.forEach { p ->
            assertEquals(p.name, EQ_BANDS.size, p.gains.size)
            EnhancerLevel.entries.forEach { e ->
                val out = AudioDsp(22050, 1, DspConfig(p.gains, e)).process(sine(22050, 2500.0, 1.0))
                assertTrue(out.all { abs(it) <= 1f && !it.isNaN() })
            }
        }
    }

    /** Narration-like partials that stop at 8 kHz, as a lossy encoder leaves them. */
    private fun bandLimited(rate: Int) = FloatArray(rate) { i ->
        (200..8000 step 200).sumOf { f -> 0.4 / (f / 20.0) * sin(2 * PI * f * i / rate + f) }.toFloat()
    }
    /** Total power between two frequencies, over the last 16384 samples. */
    private fun energy(x: FloatArray, rate: Int, from: Int, to: Int): Double {
        val n = 16384
        val re = DoubleArray(n) { x[x.size - n + it] * (0.5 - 0.5 * cos(2 * PI * it / n)) }
        val im = DoubleArray(n)
        Fft(n).transform(re, im, false)
        return (from * n / rate..to * n / rate).sumOf { (re[it].pow(2) + im[it].pow(2)) / (n.toDouble() * n) }
    }

    @Test fun replicationFillsTheMissingHighBand() {
        val x = bandLimited(44100)
        assertTrue(energy(x, 44100, 9500, 14000) < 1e-9)
        val high = AudioDsp(44100, 1, DspConfig(enhancer = EnhancerLevel.HIGH)).process(x)
        val low = AudioDsp(44100, 1, DspConfig(enhancer = EnhancerLevel.LOW)).process(x)
        assertEquals(x.size, high.size)
        assertTrue("added ${energy(high, 44100, 9500, 14000)}", energy(high, 44100, 9500, 14000) > 3e-8)
        assertTrue(energy(high, 44100, 9500, 14000) > 2 * energy(low, 44100, 9500, 14000))
        // Added content stays below the original.
        assertTrue(energy(high, 44100, 9500, 14000) < energy(high, 44100, 4000, 8000))
    }

    /** The added band must hold still on a steady sound, even while the content's edge flickers. */
    @Test fun addedBandDoesNotChirp() {
        val rate = 44100
        // A faint 11 kHz partial blinks on and off, moving where the content seems to end.
        val x = bandLimited(rate).let { base -> FloatArray(rate * 2) { i ->
            base[i % rate] + if (i / 4000 % 2 == 0) (0.0004 * sin(2 * PI * 11000 * i / rate)).toFloat() else 0f
        } }
        val out = AudioDsp(rate, 1, DspConfig(enhancer = EnhancerLevel.HIGH)).process(x)
        val blocks = (3..9).map { energy(out.copyOfRange(0, rate + it * 4400), rate, 12500, 15500) }
        assertTrue("$blocks", db(sqrt(blocks.max()), sqrt(blocks.min())) < 3)
    }

    @Test fun lowRateAudioIsDoubledAndExtended() {
        val dsp = AudioDsp(16000, 1, DspConfig(enhancer = EnhancerLevel.HIGH))
        val out = dsp.process(bandLimited(16000))
        assertEquals(32000, dsp.outputRate)
        assertEquals(32000, out.size)
        assertTrue(energy(out, 32000, 8500, 12000) > 3e-8)
    }

    @Test fun upsamplerKeepsTheToneWithoutAMirrorImage() {
        val up = Upsampler2x()
        val pair = DoubleArray(2)
        val out = FloatArray(32000)
        sine(16000, 3000.0, 0.5).forEachIndexed { i, x -> up.process(x.toDouble(), pair); out[i * 2] = pair[0].toFloat(); out[i * 2 + 1] = pair[1].toFloat() }
        assertEquals(0.5, level(out, 32000, 3000.0), 0.01)
        assertTrue(level(out, 32000, 13000.0) < 0.005)
    }

    /** Without anything to add, the overlapping frames must rebuild the signal exactly. */
    @Test fun framingIsTransparent() {
        val r = BandReplicator(44100, 0.0, 6.0, 20000.0)
        val x = sine(44100, 997.0, 0.5)
        val out = x.map { r.process(it.toDouble()) }
        for (i in r.delay until x.size step 101) assertEquals(x[i - r.delay].toDouble(), out[i], 1e-6)
    }

    /** Listening fatigue: the range the ear is most sensitive to is only nudged, never boosted hard. */
    @Test fun highStaysGentleWhereTheEarTires() {
        listOf(22050, 44100).forEach { rate ->
            val speech = FloatArray(rate) { i -> listOf(300.0, 1500.0, 4000.0).sumOf { f -> 0.03 * sin(2 * PI * f * i / rate) }.toFloat() }
            val out = AudioDsp(rate, 1, DspConfig(enhancer = EnhancerLevel.HIGH), mayUpsample = false).process(speech)
            assertEquals(rate, out.size)
            val tilt = db(level(out, rate, 4000.0), level(out, rate, 300.0))
            assertTrue("$rate: $tilt dB", tilt > -1 && tilt < 3)
        }
    }

    @Test fun sharpSibilanceIsSoftened() {
        val hiss = FloatArray(44100) { i -> (0.02 * sin(2 * PI * 2000 * i / 44100.0) + 0.2 * sin(2 * PI * 7000 * i / 44100.0)).toFloat() }
        val out = AudioDsp(44100, 1, DspConfig(enhancer = EnhancerLevel.HIGH)).process(hiss)
        assertTrue(db(level(out, 44100, 7000.0), level(out, 44100, 2000.0)) < 20.0 - 1)
    }

    private fun smooth(rate: Int = 44100) = AudioDsp(rate, 1, DspConfig(enhancer = EnhancerLevel.HIGH, method = EnhancerMethod.SMOOTH))

    @Test fun smoothAddsHighsAndHoldsStill() {
        val x = bandLimited(44100)
        val out = smooth().process(x)
        assertEquals(x.size, out.size)
        assertTrue("${energy(out, 44100, 9000, 13000)}", energy(out, 44100, 9000, 13000) > 10 * energy(x, 44100, 9000, 13000) + 1e-9)
        val blocks = (0..5).map { energy(out.copyOfRange(0, 20000 + it * 4400), 44100, 9000, 13000) }
        assertTrue("$blocks", db(sqrt(blocks.max()), sqrt(blocks.min())) < 2)
    }

    @Test fun smoothSoftensSibilanceAndStaysFinite() {
        val hiss = FloatArray(44100) { i -> (0.02 * sin(2 * PI * 2000 * i / 44100.0) + 0.2 * sin(2 * PI * 7000 * i / 44100.0)).toFloat() }
        val out = smooth().process(hiss)
        assertTrue(db(level(out, 44100, 7000.0), level(out, 44100, 2000.0)) < 19.0)
        assertTrue(smooth(16000).process(sine(16000, 3000.0, 1.0)).all { abs(it) <= 1f && !it.isNaN() })
        assertTrue(smooth().process(FloatArray(2000)).all { it == 0f })
    }

    @Test fun upsamplesOnlyLowRates() {
        assertTrue(enhancerUpsamples(22050, EnhancerLevel.LOW))
        assertFalse(enhancerUpsamples(44100, EnhancerLevel.HIGH))
        assertFalse(enhancerUpsamples(22050, EnhancerLevel.OFF))
    }

    @Test fun channelsStayIndependent() {
        val stereo = FloatArray(2000) { if (it % 2 == 0) 0.5f else 0f }
        val out = AudioDsp(44100, 2, DspConfig(EqPreset.WARM_NARRATOR.gains, EnhancerLevel.MEDIUM)).process(stereo)
        assertTrue(out.filterIndexed { i, _ -> i % 2 == 1 }.all { it == 0f })
    }
}
