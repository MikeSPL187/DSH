package com.dsh.feature.settings.logic

import com.dsh.core.model.PublicNetGuard
import com.dsh.core.model.SecretScrubber
import com.dsh.core.model.parseBoundedJson
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.protocol.SafePublicDns
import com.dsh.runtime.host.McpServers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import okio.Buffer
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Клиент OAuth 2.1 Authorization Code + PKCE (`S256`) для удалённых Streamable HTTP MCP-серверов:
 * - PKCE `code_verifier` хранится исключительно в оперативной памяти ([pendingRef]) с TTL 10 минут
 *   и атомарно обнуляется при первой обработке callback URI;
 * - все HTTP-запросы (`discoverMetadata`, `handleCallbackAndExchange`) защищены [PublicNetGuard],
 *   [SafePublicDns], отключёнными редиректами (`300..399` -> отказ от SSRF) и лимитом `<= 64 КБ` с [parseBoundedJson];
 * - буферизованный [incomingCallbacks] (`replay = 1`, `extraBufferCapacity = 4`) гарантирует, что deep link
 *   `app.dsh.mobile://oauth/mcp`, пришедший в `MainActivity.onCreate`/`onNewIntent`, не потеряется.
 */
object McpOAuthClient {
    const val REDIRECT_URI = "app.dsh.mobile://oauth/mcp"
    const val PENDING_TTL_MS = 10 * 60_000L
    const val MAX_OAUTH_JSON_BYTES = 64 * 1024

    data class ServerMetadata(
        val issuer: String = "",
        val authorizationEndpoint: String,
        val tokenEndpoint: String,
        val registrationEndpoint: String? = null,
        val scopesSupported: List<String> = emptyList(),
    )

    data class PendingAuth(
        val serverName: String,
        val serverUrl: String,
        val authorizationEndpoint: String,
        val tokenEndpoint: String,
        val clientId: String,
        val scopes: List<String>,
        val codeVerifier: String,
        val state: String,
        val createdAtMs: Long,
        val allowLoopback: Boolean = false,
    )

    data class ExchangeOutcome(
        val serverName: String,
        val serverUrl: String,
        val accessToken: String,
        val tokenType: String = "Bearer",
        val expiresInSeconds: Long? = null,
        val scope: String? = null,
    )

    sealed interface AuthFlowState {
        data object Idle : AuthFlowState
        data class Authorizing(
            val serverName: String,
            val serverUrl: String,
            val createdAtMs: Long,
        ) : AuthFlowState

        data class Exchanging(
            val serverName: String,
            val serverUrl: String,
        ) : AuthFlowState

        data class Completed(
            val serverName: String,
            val serverUrl: String,
            val accessToken: String,
        ) : AuthFlowState

        data class Failed(
            val serverName: String?,
            val message: String,
        ) : AuthFlowState
    }

    private val defaultClient = OkHttpClient()
    private val json = Json { ignoreUnknownKeys = true }
    private val pendingRef = AtomicReference<PendingAuth?>(null)
    private val exchangeMutex = Mutex()
    @Volatile
    private var lastExchangedCallback: Pair<String, ExchangeOutcome>? = null

    private val _state = MutableStateFlow<AuthFlowState>(AuthFlowState.Idle)
    val state: StateFlow<AuthFlowState> = _state.asStateFlow()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val _incomingCallbacks = MutableSharedFlow<String>(
        replay = 1,
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val incomingCallbacks: SharedFlow<String> = _incomingCallbacks.asSharedFlow()

    fun hasPendingAuth(): Boolean = pendingRef.get() != null

    /** Доставить входящий deep-link `app.dsh.mobile://oauth/mcp?...` из `MainActivity`. */
    fun deliverCallbackUri(rawUri: String): Boolean {
        val trimmed = rawUri.trim()
        if (!isMatchingRedirectCallback(trimmed)) return false
        return _incomingCallbacks.tryEmit(trimmed)
    }

    fun isMatchingRedirectCallback(rawUri: String): Boolean {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty() || trimmed.length > 8192 || trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return false
        }
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        return uri.scheme?.equals("app.dsh.mobile", ignoreCase = true) == true &&
            uri.host?.equals("oauth", ignoreCase = true) == true &&
            (uri.path == "/mcp" || uri.path == "/mcp/")
    }

    /** RFC 8414 `/.well-known/oauth-authorization-server` автообнаружение для MCP HTTP-сервера. */
    suspend fun discoverMetadata(
        mcpServerUrl: String,
        baseClient: OkHttpClient = defaultClient,
    ): Result<ServerMetadata> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val safeServerUrl = PublicNetGuard.validateRemoteHttpUrl(mcpServerUrl.trim(), allowLoopback = true)
                ?: throw IllegalArgumentException("Blocked or invalid MCP server URL")
            val allowLoopback = isExplicitLoopbackServerUrl(safeServerUrl)
            val candidates = buildWellKnownUrls(safeServerUrl)
            require(candidates.isNotEmpty()) { "Could not derive OAuth discovery URL" }

            var lastError: Throwable? = null
            for (candidate in candidates) {
                val safeCandidate = PublicNetGuard.validateRemoteHttpUrl(candidate, allowLoopback = allowLoopback) ?: continue
                val attempt = runCatching { fetchMetadataFromUrl(safeCandidate, baseClient, allowLoopback = allowLoopback) }
                if (attempt.isSuccess) {
                    return@runSuspendCatching attempt.getOrThrow()
                }
                lastError = attempt.exceptionOrNull()
            }
            throw (lastError ?: IllegalStateException("OAuth metadata discovery failed"))
        }
    }

    /**
     * Сгенерировать пару PKCE (`S256`), сохранить `codeVerifier` только в оперативной памяти
     * и вернуть готовый `authorizationUrl` для открытия в Custom Tabs / системном браузере.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun beginAuthorization(
        serverName: String,
        serverUrl: String,
        authorizationEndpoint: String,
        tokenEndpoint: String,
        clientId: String,
        scopes: List<String> = emptyList(),
        redirectUri: String = REDIRECT_URI,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<String> = runCatching {
        val cleanName = serverName.trim()
        require(McpServers.validName(cleanName)) { "Invalid MCP server name" }
        val cleanServerUrl = PublicNetGuard.validateRemoteHttpUrl(serverUrl.trim(), allowLoopback = true)
            ?: throw IllegalArgumentException("Invalid MCP server URL")
        val allowLoopback = isExplicitLoopbackServerUrl(cleanServerUrl)
        val cleanAuthUrl = PublicNetGuard.validateRemoteHttpUrl(authorizationEndpoint.trim(), allowLoopback = allowLoopback)
            ?: throw IllegalArgumentException("Blocked or invalid OAuth authorization URL")
        val cleanTokenUrl = PublicNetGuard.validateRemoteHttpUrl(tokenEndpoint.trim(), allowLoopback = allowLoopback)
            ?: throw IllegalArgumentException("Blocked or invalid OAuth token URL")
        val cleanClientId = clientId.trim()
        require(cleanClientId.isNotEmpty() && cleanClientId.none { it.isISOControl() }) { "Client ID is required" }
        val cleanScopes = scopes
            .flatMap { it.split(' ', ',', '\t', '\n') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val pair = OAuthPkce.createPair()
        val authUrl = OAuthPkce.buildAuthorizationUrl(
            authorizationEndpoint = cleanAuthUrl,
            clientId = cleanClientId,
            redirectUri = redirectUri,
            pair = pair,
            scopes = cleanScopes,
        )
        _incomingCallbacks.resetReplayCache()
        lastExchangedCallback = null
        pendingRef.set(
            PendingAuth(
                serverName = cleanName,
                serverUrl = cleanServerUrl,
                authorizationEndpoint = cleanAuthUrl,
                tokenEndpoint = cleanTokenUrl,
                clientId = cleanClientId,
                scopes = cleanScopes,
                codeVerifier = pair.codeVerifier,
                state = pair.state,
                createdAtMs = nowMs,
                allowLoopback = allowLoopback,
            ),
        )
        _state.value = AuthFlowState.Authorizing(
            serverName = cleanName,
            serverUrl = cleanServerUrl,
            createdAtMs = nowMs,
        )
        authUrl
    }

    /**
     * Одноразово проверить `state` и TTL из callback URI и обменять `code` + `code_verifier` на `access_token`.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    suspend fun handleCallbackAndExchange(
        callbackUri: String,
        baseClient: OkHttpClient = defaultClient,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<ExchangeOutcome> = withContext(Dispatchers.IO) {
        exchangeMutex.withLock {
            _incomingCallbacks.resetReplayCache()
            val trimmedUri = callbackUri.trim()

            lastExchangedCallback?.let { (prevUri, prevOutcome) ->
                if (prevUri == trimmedUri && _state.value is AuthFlowState.Completed) {
                    return@withLock Result.success(prevOutcome)
                }
            }

            val pending = pendingRef.getAndSet(null)
            if (pending == null) {
                val err = IllegalStateException("No pending OAuth 2.1 authorization session")
                _state.value = AuthFlowState.Failed(null, err.message!!)
                return@withLock Result.failure(err)
            }

            runSuspendCatching {
                if (nowMs < pending.createdAtMs || nowMs - pending.createdAtMs > PENDING_TTL_MS) {
                    error("OAuth 2.1 session expired; please start sign-in again")
                }
                require(isMatchingRedirectCallback(trimmedUri)) { "Invalid OAuth callback URI" }
                val uri = URI(trimmedUri)
                require(uri.rawUserInfo == null) { "Callback URI must not contain userinfo" }
                val params = parseQueryParams(uri.rawQuery.orEmpty())

                val receivedState = params["state"].orEmpty()
                val stateMatches = receivedState.isNotEmpty() && MessageDigest.isEqual(
                    receivedState.toByteArray(Charsets.UTF_8),
                    pending.state.toByteArray(Charsets.UTF_8),
                )
                require(stateMatches) { "OAuth state mismatch" }

                val oauthErr = params["error"]?.trim().orEmpty()
                if (oauthErr.isNotEmpty()) {
                    val desc = params["error_description"]?.trim().orEmpty()
                    val detail = if (desc.isNotEmpty()) "$oauthErr: $desc" else oauthErr
                    error("OAuth authorization denied (${SecretScrubber.scrub(detail).take(200)})")
                }

                val code = params["code"]?.trim().orEmpty()
                require(code.isNotEmpty() && code.length <= 2048 && code.none { it.isISOControl() }) {
                    "Missing or invalid OAuth authorization code"
                }

                val safeTokenUrl = PublicNetGuard.validateRemoteHttpUrl(
                    pending.tokenEndpoint,
                    allowLoopback = pending.allowLoopback,
                ) ?: error("Blocked OAuth token endpoint")
                _state.value = AuthFlowState.Exchanging(pending.serverName, pending.serverUrl)

                val client = buildHardenedOAuthHttpClient(baseClient, safeTokenUrl, allowLoopback = pending.allowLoopback)
                val form = FormBody.Builder()
                    .add("grant_type", "authorization_code")
                    .add("code", code)
                    .add("redirect_uri", REDIRECT_URI)
                    .add("client_id", pending.clientId)
                    .add("code_verifier", pending.codeVerifier)
                    .build()

                val req = Request.Builder()
                    .url(safeTokenUrl)
                    .header("Accept", "application/json")
                    .header("Cache-Control", "no-store")
                    .post(form)
                    .build()

                val outcome = client.newCall(req).execute().use { resp ->
                    if (resp.code in 300..399) {
                        error("OAuth token endpoint redirect (HTTP ${resp.code}) is blocked for security")
                    }
                    val body = resp.body ?: error("Empty response from OAuth token endpoint")
                    val rawJson = readBoundedUtf8(body, MAX_OAUTH_JSON_BYTES)
                    if (!resp.isSuccessful) {
                        val parsedErr = runCatching {
                            val obj = json.parseBoundedJson(rawJson) as? JsonObject
                            val e = (obj?.get("error") as? JsonPrimitive)?.contentOrNull
                            val d = (obj?.get("error_description") as? JsonPrimitive)?.contentOrNull
                            listOfNotNull(e, d).joinToString(": ").takeIf { it.isNotBlank() }
                        }.getOrNull() ?: "HTTP ${resp.code}"
                        error("Token exchange failed: ${SecretScrubber.scrub(parsedErr).take(200)}")
                    }
                    val root = json.parseBoundedJson(rawJson) as? JsonObject
                        ?: error("Invalid JSON from OAuth token endpoint")
                    val token = (root["access_token"] as? JsonPrimitive)
                        ?.takeIf { it.isString }
                        ?.contentOrNull
                        ?.trim()
                        .orEmpty()
                    require(token.isNotEmpty() && token.none { it.isWhitespace() || it.isISOControl() }) {
                        "OAuth token response did not contain a valid access_token"
                    }
                    val tokenType = (root["token_type"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifEmpty { "Bearer" }
                    val expiresIn = (root["expires_in"] as? JsonPrimitive)?.longOrNull
                    val grantedScope = (root["scope"] as? JsonPrimitive)?.contentOrNull?.trim()
                    ExchangeOutcome(
                        serverName = pending.serverName,
                        serverUrl = pending.serverUrl,
                        accessToken = token,
                        tokenType = tokenType,
                        expiresInSeconds = expiresIn,
                        scope = grantedScope,
                    )
                }

                val completed = AuthFlowState.Completed(
                    serverName = outcome.serverName,
                    serverUrl = outcome.serverUrl,
                    accessToken = outcome.accessToken,
                )
                lastExchangedCallback = trimmedUri to outcome
                _state.value = completed
                outcome
            }.onFailure { err ->
                val cleanMsg = SecretScrubber.scrub(err.message ?: "OAuth token exchange failed").take(240)
                _state.value = AuthFlowState.Failed(pending.serverName, cleanMsg)
            }
        }
    }

    /** Вызывается сразу после сохранения токена в [ApiKeyVault], чтобы стереть его из оперативной памяти. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun acknowledgeCompleted() {
        lastExchangedCallback = null
        _incomingCallbacks.resetReplayCache()
        _state.value = AuthFlowState.Idle
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun cancelPending() {
        pendingRef.set(null)
        lastExchangedCallback = null
        _incomingCallbacks.resetReplayCache()
        _state.value = AuthFlowState.Idle
    }

    private fun fetchMetadataFromUrl(
        safeUrl: String,
        baseClient: OkHttpClient,
        allowLoopback: Boolean,
    ): ServerMetadata {
        val client = buildHardenedOAuthHttpClient(baseClient, safeUrl, allowLoopback = allowLoopback)
        val req = Request.Builder()
            .url(safeUrl)
            .header("Accept", "application/json")
            .get()
            .build()
        return client.newCall(req).execute().use { resp ->
            if (resp.code in 300..399) {
                error("OAuth discovery redirect (HTTP ${resp.code}) is blocked")
            }
            if (!resp.isSuccessful) {
                error("OAuth metadata HTTP ${resp.code}")
            }
            val body = resp.body ?: error("Empty OAuth metadata body")
            val raw = readBoundedUtf8(body, MAX_OAUTH_JSON_BYTES)
            val obj = json.parseBoundedJson(raw) as? JsonObject
                ?: error("Invalid OAuth metadata JSON")
            val authEp = (obj["authorization_endpoint"] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.contentOrNull
                ?.trim()
                ?.let { PublicNetGuard.validateRemoteHttpUrl(it, allowLoopback = allowLoopback) }
                ?: error("Missing or invalid authorization_endpoint")
            val tokenEp = (obj["token_endpoint"] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.contentOrNull
                ?.trim()
                ?.let { PublicNetGuard.validateRemoteHttpUrl(it, allowLoopback = allowLoopback) }
                ?: error("Missing or invalid token_endpoint")
            val regEp = (obj["registration_endpoint"] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.contentOrNull
                ?.trim()
                ?.let { PublicNetGuard.validateRemoteHttpUrl(it, allowLoopback = allowLoopback) }
            val issuer = (obj["issuer"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim().orEmpty()
            val scopes = (obj["scopes_supported"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull?.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            ServerMetadata(
                issuer = issuer,
                authorizationEndpoint = authEp,
                tokenEndpoint = tokenEp,
                registrationEndpoint = regEp,
                scopesSupported = scopes,
            )
        }
    }

    private fun buildWellKnownUrls(serverUrl: String): List<String> {
        val parsed = serverUrl.toHttpUrlOrNull() ?: return emptyList()
        val path = parsed.encodedPath.trimEnd('/')
        if (path.endsWith("/.well-known/oauth-authorization-server")) {
            return listOf(parsed.newBuilder().query(null).fragment(null).build().toString())
        }
        val rootUrl = parsed.newBuilder()
            .encodedPath("/.well-known/oauth-authorization-server")
            .query(null)
            .fragment(null)
            .build()
            .toString()
        if (path.isEmpty() || path == "/") {
            return listOf(rootUrl)
        }
        val pathAwareUrl = parsed.newBuilder()
            .encodedPath("/.well-known/oauth-authorization-server$path")
            .query(null)
            .fragment(null)
            .build()
            .toString()
        return listOf(pathAwareUrl, rootUrl).distinct()
    }

    private fun isExplicitLoopbackServerUrl(validatedServerUrl: String): Boolean =
        validatedServerUrl.toHttpUrlOrNull()?.host?.let(PublicNetGuard::isExplicitLoopbackHost) == true

    private fun buildHardenedOAuthHttpClient(
        baseClient: OkHttpClient,
        validatedUrl: String,
        allowLoopback: Boolean,
    ): OkHttpClient {
        val parsed = validatedUrl.toHttpUrlOrNull() ?: error("Invalid OAuth URL")
        val isHttp = parsed.scheme == "http"
        val isLoopback = allowLoopback && PublicNetGuard.isExplicitLoopbackHost(parsed.host)
        return baseClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(
                SafePublicDns(
                    allowLoopback = isLoopback,
                    delegate = baseClient.dns,
                    allowLan = false,
                    requireLocalOrLan = isHttp,
                ),
            )
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private fun readBoundedUtf8(body: ResponseBody, maxBytes: Int): String {
        val contentLen = body.contentLength()
        require(contentLen <= maxBytes.toLong()) { "OAuth JSON exceeds $maxBytes bytes" }
        val source = body.source()
        val buffer = Buffer()
        while (!source.exhausted()) {
            val remaining = (maxBytes + 1L) - buffer.size
            if (remaining <= 0L) break
            val n = source.read(buffer, minOf(8192L, remaining))
            if (n <= 0L) break
        }
        require(buffer.size <= maxBytes.toLong()) { "OAuth JSON response exceeds $maxBytes bytes" }
        return buffer.readUtf8()
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val rawKey = if (eq >= 0) pair.substring(0, eq) else pair
            val rawVal = if (eq >= 0) pair.substring(eq + 1) else ""
            val key = URLDecoder.decode(rawKey, "UTF-8")
            val value = URLDecoder.decode(rawVal, "UTF-8")
            if (key.isNotEmpty() && key !in out) {
                out[key] = value
            }
        }
        return out
    }
}
