package com.dsh.feature.settings.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.SheetTitle
import com.dsh.core.designsystem.kit.Spinner
import com.dsh.core.designsystem.kit.SubNote
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.small
import com.dsh.feature.settings.R
import com.dsh.feature.settings.logic.McpOAuthClient
import com.dsh.runtime.host.McpServers
import kotlinx.coroutines.launch

/**
 * Лист входа в удалённый HTTP MCP-сервер по OAuth 2.1 (`S256` PKCE) через Custom Tabs / системный браузер.
 *
 * Поддерживает RFC 8414 `Auto-discover` (`/.well-known/oauth-authorization-server`), ручное заполнение
 * `Auth URL` / `Token URL` / `Client ID` / `Scopes`, отображение живого статуса [McpOAuthClient.state]
 * и автоматическое сохранение полученного токена через [SettingsActions.mcpSave] + очистку из RAM.
 */
@Composable
internal fun ColumnScope.McpOAuthSheet(
    initialServerName: String,
    initialServerUrl: String,
    existingEditing: Boolean,
    a: SettingsActions,
    toast: ToastState,
    onSignedIn: (() -> Unit)? = null,
    existingNames: List<String> = emptyList(),
    close: () -> Unit,
) {
    val c = Dsh.colors
    val context = LocalContext.current
    val resources = context.resources
    val scope = rememberCoroutineScope()
    val flowState by McpOAuthClient.state.collectAsState()

    var serverName by rememberSaveable(initialServerName) { mutableStateOf(initialServerName) }
    var serverUrl by rememberSaveable(initialServerUrl) { mutableStateOf(initialServerUrl) }
    var authUrl by rememberSaveable(initialServerUrl) { mutableStateOf("") }
    var tokenUrl by rememberSaveable(initialServerUrl) { mutableStateOf("") }
    var clientId by rememberSaveable(initialServerUrl) { mutableStateOf("") }
    var scopesRaw by rememberSaveable(initialServerUrl) { mutableStateOf("") }
    var discovering by remember { mutableStateOf(false) }
    var savingCompleted by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf("") }

    val discoveredMsg = stringResource(R.string.w6_st_mcp_oauth_discovered)
    val launchFailedMsg = stringResource(R.string.w6_st_mcp_oauth_launch_failed)
    val saveFailedMsg = stringResource(R.string.st_mcp_save_failed)

    fun clearErrors() {
        localError = ""
        if (McpOAuthClient.state.value is McpOAuthClient.AuthFlowState.Failed) {
            McpOAuthClient.cancelPending()
        }
    }

    LaunchedEffect(initialServerName) {
        if (McpOAuthClient.state.value is McpOAuthClient.AuthFlowState.Failed) {
            McpOAuthClient.cancelPending()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (McpOAuthClient.state.value is McpOAuthClient.AuthFlowState.Failed) {
                McpOAuthClient.cancelPending()
            }
        }
    }

    LaunchedEffect(Unit) {
        McpOAuthClient.incomingCallbacks.collect { rawCallback ->
            if (McpOAuthClient.hasPendingAuth()) {
                McpOAuthClient.handleCallbackAndExchange(rawCallback)
            }
        }
    }

    LaunchedEffect(flowState) {
        val completed = flowState as? McpOAuthClient.AuthFlowState.Completed ?: return@LaunchedEffect
        if (savingCompleted) return@LaunchedEffect
        val targetName = serverName.trim()
        if (targetName.isNotEmpty() && !completed.serverName.equals(targetName, ignoreCase = true)) {
            return@LaunchedEffect
        }
        savingCompleted = true
        val ok = try {
            a.mcpSave(
                http = true,
                name = completed.serverName,
                where = completed.serverUrl,
                token = completed.accessToken,
                envSecrets = emptyMap(),
                editing = existingEditing,
            )
        } finally {
            McpOAuthClient.acknowledgeCompleted()
            savingCompleted = false
        }
        if (ok) {
            toast.show(resources.getString(R.string.w6_st_mcp_oauth_done, completed.serverName))
            onSignedIn?.invoke()
            close()
        } else {
            toast.show(saveFailedMsg)
        }
    }

    val cleanName = serverName.trim()
    val cleanUrl = serverUrl.trim()
    val cleanAuth = authUrl.trim()
    val cleanToken = tokenUrl.trim()
    val cleanClient = clientId.trim()
    val duplicateName = !existingEditing && cleanName.isNotEmpty() && existingNames.any { nameKey(it) == nameKey(cleanName) }
    fun matchesServer(stName: String?): Boolean =
        stName == null || (cleanName.isNotEmpty() && stName.equals(cleanName, ignoreCase = true))
    val validationError = when {
        !existingEditing && cleanName.isNotEmpty() && !McpServers.validName(cleanName) ->
            stringResource(R.string.st_mcp_bad_name)
        duplicateName -> stringResource(R.string.st_mcp_taken)
        !existingEditing && cleanUrl.isNotEmpty() && !McpServers.validUrl(cleanUrl) ->
            stringResource(R.string.st_mcp_bad_url)
        else -> ""
    }
    val canDiscover = McpServers.validUrl(cleanUrl) && !discovering
    val isExchanging = (flowState as? McpOAuthClient.AuthFlowState.Exchanging)?.let { matchesServer(it.serverName) } == true || savingCompleted
    val canLaunch = McpServers.validName(cleanName) &&
        !duplicateName &&
        McpServers.validUrl(cleanUrl) &&
        cleanAuth.isNotEmpty() &&
        cleanToken.isNotEmpty() &&
        cleanClient.isNotEmpty() &&
        !discovering &&
        !isExchanging

    Column(
        modifier = Modifier.fillMaxWidth().imePadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SheetTitle(stringResource(R.string.w6_st_mcp_oauth_title))

        if (!existingEditing) {
            ObField(stringResource(R.string.st_mcp_name), serverName, { serverName = it.take(32); clearErrors() }, "github")
            ObField(
                stringResource(R.string.st_mcp_url),
                serverUrl,
                { serverUrl = it; clearErrors() },
                "https://example.com/mcp",
                mono = true,
                keyboard = KeyboardType.Uri,
            )
            if (validationError.isNotEmpty()) {
                Text(
                    text = validationError,
                    style = small(12.5.sp, 17.sp),
                    color = c.danger,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
            }
        } else {
            Text(
                text = "$cleanName · $cleanUrl",
                style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 12.5.sp),
                color = c.t2,
            )
        }

        KBtn(
            stringResource(if (discovering) R.string.w6_st_mcp_oauth_discovering else R.string.w6_st_mcp_oauth_discover),
            {
                clearErrors()
                discovering = true
                scope.launch {
                    val res = try {
                        McpOAuthClient.discoverMetadata(cleanUrl)
                    } finally {
                        discovering = false
                    }
                    res.fold(
                        onSuccess = { meta ->
                            authUrl = meta.authorizationEndpoint
                            tokenUrl = meta.tokenEndpoint
                            if (scopesRaw.isBlank() && meta.scopesSupported.isNotEmpty()) {
                                scopesRaw = meta.scopesSupported.joinToString(" ")
                            }
                            toast.show(discoveredMsg)
                        },
                        onFailure = { err ->
                            localError = resources.getString(
                                R.string.w6_st_mcp_oauth_discover_failed,
                                err.message ?: resources.getString(R.string.st_unknown_error),
                            )
                        },
                    )
                }
            },
            Modifier.fillMaxWidth(),
            kind = BtnKind.Ghost,
            height = 42.dp,
            radius = 12.dp,
            fontSize = 14.sp,
            enabled = canDiscover,
            busy = discovering,
        )

        ObField(
            stringResource(R.string.w6_st_mcp_oauth_auth_url),
            authUrl,
            { authUrl = it; clearErrors() },
            "https://example.com/oauth/authorize",
            mono = true,
            keyboard = KeyboardType.Uri,
        )
        ObField(
            stringResource(R.string.w6_st_mcp_oauth_token_url),
            tokenUrl,
            { tokenUrl = it; clearErrors() },
            "https://example.com/oauth/token",
            mono = true,
            keyboard = KeyboardType.Uri,
        )
        ObField(
            stringResource(R.string.w6_st_mcp_oauth_client_id),
            clientId,
            { clientId = it; clearErrors() },
            "dsh-mobile-client",
            mono = true,
        )
        ObField(
            stringResource(R.string.w6_st_mcp_oauth_scopes),
            scopesRaw,
            { scopesRaw = it },
            "mcp:tools read",
            mono = true,
        )

        val statusBanner: Pair<String, Boolean>? = if (localError.isNotBlank()) {
            localError to true
        } else {
            when (val st = flowState) {
                is McpOAuthClient.AuthFlowState.Authorizing ->
                    if (matchesServer(st.serverName)) stringResource(R.string.w6_st_mcp_oauth_status_wait) to false else null
                is McpOAuthClient.AuthFlowState.Exchanging ->
                    if (matchesServer(st.serverName)) stringResource(R.string.w6_st_mcp_oauth_status_exchange) to false else null
                is McpOAuthClient.AuthFlowState.Failed ->
                    if (matchesServer(st.serverName)) st.message to true else null
                else -> null
            }
        }
        statusBanner?.let { (text, isErr) ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (isErr) c.dangerSoft else c.warnSoft)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!isErr) {
                    Spinner(c.warn, 14.dp)
                }
                Text(
                    text = text,
                    style = small(12.5.sp, 17.5.sp),
                    color = if (isErr) c.danger else c.warn,
                )
            }
        }

        SubNote(stringResource(R.string.w6_st_mcp_oauth_redirect_note, McpOAuthClient.REDIRECT_URI))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KBtn(
                stringResource(R.string.st_cancel),
                {
                    McpOAuthClient.cancelPending()
                    close()
                },
                Modifier.weight(1f),
                kind = BtnKind.Ghost,
                height = 50.dp,
                radius = 16.dp,
                horizontal = 10.dp,
            )
            KBtn(
                stringResource(R.string.st_mcp_oauth_signin_short),
                {
                    clearErrors()
                    val scopes = scopesRaw.split(' ', ',', '\t', '\n').map { it.trim() }.filter { it.isNotEmpty() }
                    val authRes = McpOAuthClient.beginAuthorization(
                        serverName = cleanName,
                        serverUrl = cleanUrl,
                        authorizationEndpoint = cleanAuth,
                        tokenEndpoint = cleanToken,
                        clientId = cleanClient,
                        scopes = scopes,
                    )
                    authRes.fold(
                        onSuccess = { urlToOpen ->
                            val launched = launchCustomTabOrBrowser(context, urlToOpen)
                            if (!launched) {
                                McpOAuthClient.cancelPending()
                                localError = launchFailedMsg
                            }
                        },
                        onFailure = { err ->
                            localError = err.message ?: launchFailedMsg
                        },
                    )
                },
                Modifier.weight(1.2f),
                kind = BtnKind.Primary,
                height = 50.dp,
                radius = 16.dp,
                horizontal = 10.dp,
                enabled = canLaunch,
                busy = isExchanging,
            )
        }
    }
}

private fun launchCustomTabOrBrowser(context: android.content.Context, authUrl: String): Boolean = runCatching {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)).apply {
        val extras = Bundle().apply {
            putBinder("android.support.customtabs.extra.SESSION", null)
        }
        putExtras(extras)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
    true
}.getOrDefault(false)
