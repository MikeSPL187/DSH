package com.dsh.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostUrlsTest {

    @Test
    fun `apiUrl preserves gateway prefix and safely encodes segments`() {
        assertEquals(
            "https://gw.example.com/dsh/api/session/list",
            HostUrls.apiUrl("https://gw.example.com/dsh", "session/list")?.toString(),
        )
        assertEquals(
            "http://127.0.0.1:8080/api/\$events/result",
            HostUrls.apiUrl("http://127.0.0.1:8080/", "\$events", "result")?.toString(),
        )
        assertEquals(
            "https://gw.example.com/sub/api/remote.mux",
            HostUrls.apiUrl("https://gw.example.com/sub", "remote.mux")?.toString(),
        )
    }

    @Test
    fun `apiUrl rejects traversal, query injection, fragments and control chars`() {
        assertNull(HostUrls.apiUrl("https://gw.example.com", "session/../admin"))
        assertNull(HostUrls.apiUrl("https://gw.example.com", "session/list?x=1"))
        assertNull(HostUrls.apiUrl("https://gw.example.com", "session/list#frag"))
        assertNull(HostUrls.apiUrl("https://gw.example.com", "session\\list"))
        assertNull(HostUrls.apiUrl("https://gw.example.com", "session/\nlist"))
        assertNull(HostUrls.apiUrl("not-a-url", "session/list"))
    }

    @Test
    fun `loopbackUrl builds safe 127_0_0_1 URL and rejects invalid ports`() {
        assertEquals("http://127.0.0.1:19421/", HostUrls.loopbackUrl(19421).toString())
        assertTrue(runCatching { HostUrls.loopbackUrl(0) }.isFailure)
        assertTrue(runCatching { HostUrls.loopbackUrl(70000) }.isFailure)
    }
}
