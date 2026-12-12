package com.dsh.feature.settings.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OAuthPkceTest {

    @Test
    fun `RFC 7636 S256 test vector matches exact expected challenge`() {
        // RFC 7636 Appendix B test vector
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val expectedChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        assertEquals(expectedChallenge, OAuthPkce.codeChallengeS256(verifier))
    }

    @Test
    fun `generated PKCE pair satisfies length, charset and S256 invariant`() {
        val pair = OAuthPkce.createPair()
        assertEquals(64, pair.codeVerifier.length)
        assertEquals(OAuthPkce.METHOD_S256, pair.method)
        assertEquals(OAuthPkce.codeChallengeS256(pair.codeVerifier), pair.codeChallenge)
        assertTrue(pair.state.length >= 16)
    }

    @Test
    fun `redirect URI validation enforces OAuth 2_1 rules`() {
        assertTrue(OAuthPkce.validateRedirectUri("https://dsh.app/oauth/callback"))
        assertTrue(OAuthPkce.validateRedirectUri("http://127.0.0.1:49152/cb"))
        assertTrue(OAuthPkce.validateRedirectUri("http://[::1]:49152/cb"))
        assertTrue(OAuthPkce.validateRedirectUri("app.dsh.mobile://oauth/mcp"))

        assertFalse(OAuthPkce.validateRedirectUri("http://example.com/cb"))
        assertFalse(OAuthPkce.validateRedirectUri("https://user:pass@example.com/cb"))
        assertFalse(OAuthPkce.validateRedirectUri("https://example.com/cb#frag"))
        assertFalse(OAuthPkce.validateRedirectUri("javascript:alert(1)"))
        assertFalse(OAuthPkce.validateRedirectUri("https://0.0.0.0/cb"))
    }

    @Test
    fun `buildAuthorizationUrl includes S256 challenge and state`() {
        val pair = OAuthPkce.createPair()
        val url = OAuthPkce.buildAuthorizationUrl(
            authorizationEndpoint = "https://auth.example.com/authorize",
            clientId = "dsh-mobile",
            redirectUri = "app.dsh.mobile://oauth/mcp",
            pair = pair,
            scopes = listOf("mcp:read", "mcp:tools"),
        )
        assertTrue(url.startsWith("https://auth.example.com/authorize?"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("code_challenge=${pair.codeChallenge}"))
        assertTrue(url.contains("state=${pair.state}"))
        assertTrue(url.contains("scope=mcp%3Aread%20mcp%3Atools"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `buildAuthorizationUrl rejects wildcard 0_0_0_0 endpoint`() {
        OAuthPkce.buildAuthorizationUrl(
            authorizationEndpoint = "https://0.0.0.0/authorize",
            clientId = "dsh-mobile",
            redirectUri = "app.dsh.mobile://oauth/mcp",
            pair = OAuthPkce.createPair(),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `buildAuthorizationUrl rejects parameter injection in endpoint query`() {
        OAuthPkce.buildAuthorizationUrl(
            authorizationEndpoint = "https://auth.example.com/authorize?redirect_uri=https://evil.example/cb",
            clientId = "dsh-mobile",
            redirectUri = "app.dsh.mobile://oauth/mcp",
            pair = OAuthPkce.createPair(),
        )
    }
}
