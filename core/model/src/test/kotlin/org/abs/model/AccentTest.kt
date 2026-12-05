package org.abs.model

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class AccentTest {
    private fun luminance(c: Long): Double {
        fun channel(shift: Int) = ((c shr shift and 0xFF) / 255.0).let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
    private fun contrast(a: Long, b: Long) = (maxOf(luminance(a), luminance(b)) + 0.05) / (minOf(luminance(a), luminance(b)) + 0.05)

    @Test fun everyAccentIsReadableInBothThemes() {
        Accent.entries.forEach {
            assertTrue("${it.name} on light", contrast(it.light, 0xFFFFFFFF) >= 4.5)
            assertTrue("${it.name} on dark", contrast(it.dark, 0xFF141218) >= 4.5)
        }
    }
}
