package org.abs.model

import org.junit.Assert.*
import org.junit.Test

class ReaderTest {
    @Test fun volumeKeyNavigation() {
        assertNull(ReaderSettings().turnsForward(true, false))
        val normal = ReaderSettings(volumeNav = VolumeNav.NORMAL)
        assertEquals(false, normal.turnsForward(true, false)); assertEquals(true, normal.turnsForward(false, false))
        assertNull(normal.turnsForward(true, true))
        assertEquals(true, normal.copy(volumeNav = VolumeNav.MIRRORED, volumeNavWhilePlaying = true).turnsForward(true, true))
    }
}
