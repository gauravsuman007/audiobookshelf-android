package org.abs.network

import org.junit.Assert.assertEquals
import org.junit.Test

class CastUrlTest {
    @Test fun tokenOnlyForOwnServer() {
        assertEquals("http://h:1/a?token=t", withToken("http://h:1/a", "http://h:1", "t"))
        assertEquals("http://other/a", withToken("http://other/a", "http://h:1", "t"))
        assertEquals("http://h:1/a", withToken("http://h:1/a", "https://h:1", "t"))
        assertEquals("file:///x", withToken("file:///x", "http://h", "t"))
    }
}
