package org.abs.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CastUrlTest {
    private val track = CastTrack("s1", 2, transcode = false)

    @Test fun directPlayUsesSessionTrackRoute() {
        assertEquals("http://h:1/public/session/s1/track/2", castUrl("http://h:1/api/items/i/file/f", "http://h:1", track))
    }

    @Test fun keepsServerSubpath() {
        assertEquals("https://h/abs/public/session/s1/track/2", castUrl("https://h/abs/api/items/i/file/f", "https://h/abs", track))
        assertEquals("https://h/abs/public/session/s1/track/2", castUrl("https://h/abs/api/items/i/file/f", "https://h/abs/", track))
    }

    @Test fun neverCarriesAToken() {
        assertFalse(castUrl("http://h:1/api/items/i/file/f?token=old", "http://h:1", track).contains("token"))
    }

    @Test fun leavesOtherUrlsAlone() {
        assertEquals("http://h:1/hls/s1/output.m3u8", castUrl("http://h:1/hls/s1/output.m3u8", "http://h:1", track.copy(transcode = true)))
        assertEquals("http://other/a", castUrl("http://other/a", "http://h:1", track))
        assertEquals("http://h:1/a", castUrl("http://h:1/a", "https://h:1", track))
        assertEquals("file:///x", castUrl("file:///x", "http://h", track))
        assertEquals("http://h:1/a", castUrl("http://h:1/a", "http://h:1", null))
    }
}
