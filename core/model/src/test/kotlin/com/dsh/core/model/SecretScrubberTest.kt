package com.dsh.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SecretScrubberTest {
    @Test
    fun `scrubs API keys, bearer headers, query params, and private keys`() {
        val raw = listOf(
            "GET https://example.com/?key=AIzaSyDummySecretValue0123456789012345",
            "Authorization: Bearer sk-1234567890abcdef",
            "x-goog-api-key: AIzaSyDummySecretValue0123456789012345",
            "-----BEGIN PRIVATE KEY-----\nSECRET\n-----END PRIVATE KEY-----",
        ).joinToString("\n")
        val out = SecretScrubber.scrub(raw)
        assertFalse(out.contains("AIzaSyDummySecretValue"))
        assertFalse(out.contains("sk-1234567890abcdef"))
        assertFalse(out.contains("SECRET"))
    }

    @Test
    fun `leaves normal text unchanged`() {
        val plain = "Hello world, 2 + 2 = 4"
        assertEquals(plain, SecretScrubber.scrub(plain))
    }
}
