package org.abs.model

import org.junit.Test
import org.junit.Assert.assertEquals

class LengthTest {
    @Test fun wordsLikeTheOfficialApp() {
        assertEquals("8 hr 23 min", formatLength(8 * 3600 + 23 * 60 + 40.0))
        assertEquals("27 min", formatLength(1642.0))
        assertEquals("12 sec", formatLength(12.0))
    }
    @Test fun coverShapeFollowsLibrary() {
        assertEquals(1f, LibrarySettings(1).coverWidthPerHeight, 0f)
        assertEquals(0.625f, LibrarySettings(0).coverWidthPerHeight, 0f)
    }
}
