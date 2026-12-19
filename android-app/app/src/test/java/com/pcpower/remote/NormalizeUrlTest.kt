package com.pcpower.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class NormalizeUrlTest {
    @Test fun addsSchemeAndPort() {
        assertEquals("http://100.1.2.3:8787", normalizeUrl("100.1.2.3"))
        assertEquals("http://100.1.2.3:9000", normalizeUrl(" 100.1.2.3:9000 "))
        assertEquals("https://nas.example:8787", normalizeUrl("https://nas.example"))
        assertEquals("", normalizeUrl("  "))
    }
}
