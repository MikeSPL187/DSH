package com.dsh.feature.settings.logic

import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Помощник OAuth 2.1 PKCE (`S256`) для удалённых MCP-серверов:
 * криптографически стойкий `code_verifier` (RFC 7636), `code_challenge = BASE64URL(SHA256(verifier))`,
 * и строгая валидация `redirect_uri` (только `https://`, loopback `127.0.0.1`/`[::1]` или `app.dsh.mobile://`).
 */
object OAuthPkce {
    const val METHOD_S256 = "S256"
    const val MIN_VERIFIER_LEN = 43
    const val MAX_VERIFIER_LEN = 128

    private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
    private val VERIFIER_REGEX = Regex("^[A-Za-z0-9._~-]{43,128}$")
    private val random = SecureRandom()

    data class ChallengePair(
        val codeVerifier: String,
        val codeChallenge: String,
        val method: String = METHOD_S256,
        val state: String,
    )

    fun generateCodeVerifier(length: Int = 64): String {
        require(length in MIN_VERIFIER_LEN..MAX_VERIFIER_LEN) { "PKCE verifier length must be 43..128" }
        val bytes = ByteArray(length)
        random.nextBytes(bytes)
        val out = CharArray(length)
        for (i in 0 until length) {
            out[i] = UNRESERVED[(bytes[i].toInt() and 0xFF) % UNRESERVED.length]
        }
        return String(out)
    }

    fun generateState(length: Int = 32): String {
        require(length in 16..128) { "OAuth state length must be 16..128" }
        val bytes = ByteArray(length)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).take(length)
    }

    fun codeChallengeS256(codeVerifier: String): String {
        require(VERIFIER_REGEX.matches(codeVerifier)) { "Invalid PKCE code_verifier" }
        val digest = MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    fun createPair(verifierLength: Int = 64): ChallengePair {
        val verifier = generateCodeVerifier(verifierLength)
        return ChallengePair(
            codeVerifier = verifier,
            codeChallenge = codeChallengeS256(verifier),
            method = METHOD_S256,
            state = generateState(),
        )
    }

    /**
     * Валидация `redirect_uri` по OAuth 2.1 (RFC 8252 + запрет открытого HTTP вне loopback,
     * запрет userinfo, fragment и wildcard-хостов).
     */
    fun validateRedirectUri(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        if (uri.rawFragment != null || uri.rawUserInfo != null) return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host?.lowercase()?.removePrefix("[")?.removeSuffix("]")
        return when (scheme) {
            "https" -> !host.isNullOrBlank() && host != "0.0.0.0" && host != "::"
            "http" -> host == "127.0.0.1" || host == "::1" || host == "localhost"
            "app.dsh.mobile" -> !host.isNullOrBlank()
            else -> false
        }
    }

    /** Собрать URL авторизации OAuth 2.1 с обязательным `code_challenge_method=S256` и проверенными URI. */
    fun buildAuthorizationUrl(
        authorizationEndpoint: String,
        clientId: String,
        redirectUri: String,
        pair: ChallengePair,
        scopes: List<String> = emptyList(),
    ): String {
        val endpointUri = runCatching { URI(authorizationEndpoint.trim()) }.getOrNull()
            ?: throw IllegalArgumentException("Invalid authorization endpoint")
        val epScheme = endpointUri.scheme?.lowercase()
        val epHost = endpointUri.host?.lowercase()
        val epOk = (epScheme == "https" && !epHost.isNullOrBlank()) ||
            (epScheme == "http" && epHost in setOf("127.0.0.1", "localhost", "[::1]", "::1"))
        require(epOk && endpointUri.rawUserInfo == null && endpointUri.rawFragment == null) {
            "Authorization endpoint must be HTTPS or loopback HTTP"
        }
        require(clientId.isNotBlank()) { "clientId is required" }
        require(validateRedirectUri(redirectUri)) { "Invalid OAuth 2.1 redirect_uri" }

        val params = linkedMapOf(
            "response_type" to "code",
            "client_id" to clientId.trim(),
            "redirect_uri" to redirectUri.trim(),
            "code_challenge" to pair.codeChallenge,
            "code_challenge_method" to METHOD_S256,
            "state" to pair.state,
        )
        if (scopes.isNotEmpty()) {
            params["scope"] = scopes.filter { it.isNotBlank() }.joinToString(" ")
        }
        val query = params.entries.joinToString("&") { (k, v) ->
            "${enc(k)}=${enc(v)}"
        }
        val sep = if (authorizationEndpoint.contains('?')) '&' else '?'
        return authorizationEndpoint.trim() + sep + query
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8").replace("+", "%20")
}
