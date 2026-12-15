package com.dsh.feature.settings.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.Rad
import com.dsh.core.designsystem.kit.RadNever
import com.dsh.core.designsystem.kit.StChips
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.designsystem.kit.StToggle
import com.dsh.core.designsystem.kit.SubNote
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.model.PublicNetGuard
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.settings.R
import kotlinx.coroutines.launch

/** Сколько адресов сети агента показывать в каждом списке. */
private const val MAX_NET_ROWS = 8

/** Длинный адрес — с конца: значимая часть домена справа, перенос по буквам нечитаем. */
internal fun shortHost(host: String, max: Int = 16): String {
    if (host.length <= max) return host
    val labels = host.split('.')
    var tail = labels.last()
    for (label in labels.dropLast(1).asReversed()) {
        if (tail.length + label.length + 1 > max - 1) break
        tail = "$label.$tail"
    }
    return "…\u2060" + if (tail.length < max / 2) host.takeLast(max - 1) else tail
}

/** Страница «Агент» (`30-1..30-4`, `62-4` ссылки). */
@Composable
internal fun AgentPage(
    ui: SettingsUi,
    a: SettingsActions,
    toast: ToastState,
    go: (StPage) -> Unit,
    onInstruction: (com.dsh.feature.settings.logic.InstructionScope) -> Unit,
    onLimit: (com.dsh.core.data.AgentLimit) -> Unit,
) {
    val opened = stringResource(R.string.st_clip_on)
    val closed = stringResource(R.string.st_clip_off)
    FsView {
        GLabel(stringResource(R.string.st_edits), top = 4.dp)
        Gl(Modifier.selectableGroup()) {
            row { Rad(stringResource(R.string.st_appr_ask), stringResource(R.string.st_appr_ask_sub), ui.autoApprove == false) { a.setAutoApprove(false) } }
            row { Rad(stringResource(R.string.st_appr_auto), stringResource(R.string.st_appr_auto_sub), ui.autoApprove == true) { a.setAutoApprove(true) } }
            row { RadNever(stringResource(R.string.st_appr_never), stringResource(R.string.st_appr_never_sub)) }
        }
        if (ui.autoApprove == null) SubNote(stringResource(R.string.st_appr_unavailable))
        SubNote(stringResource(R.string.st_linux_uid_note))

        GLabel(stringResource(R.string.st_phone_access))
        Gl {
            row {
                StToggle(
                    title = stringResource(R.string.st_clipboard),
                    checked = ui.clipboard,
                    onChange = { on -> a.setClipboard(on); toast.show(if (on) opened else closed) },
                    icon = DshGlyphs.Copy,
                    sub = stringResource(if (ui.clipboard) R.string.st_clipboard_on_sub else R.string.st_clipboard_sub),
                )
            }
            row {
                StToggle(
                    title = stringResource(R.string.st_third_party),
                    checked = ui.thirdPartyPlugins,
                    onChange = { on -> a.setThirdPartyPlugins(on) },
                    icon = DshGlyphs.Puzzle,
                    sub = stringResource(if (ui.thirdPartyPlugins) R.string.st_third_party_on_sub else R.string.st_third_party_sub),
                )
            }
        }

        GLabel(stringResource(R.string.st_net))
        Gl {
            row {
                StToggle(
                    title = stringResource(R.string.st_net_full),
                    checked = ui.networkFull,
                    onChange = { on -> a.setNetworkFull(on) },
                    icon = DshGlyphs.Globe,
                    sub = stringResource(if (ui.networkFull) R.string.st_net_full_on_sub else R.string.st_net_full_sub),
                )
            }
            if (!ui.networkFull) ui.networkBlocked.take(MAX_NET_ROWS).forEach { host ->
                row {
                    StRow(shortHost(host), icon = DshGlyphs.Slash, sub = stringResource(R.string.st_net_blocked)) {
                        KBtn(stringResource(R.string.st_net_allow), { a.allowNetworkHost(host) }, height = 40.dp, radius = 10.dp, fontSize = 13.5.sp, horizontal = 14.dp)
                    }
                }
            }
            ui.networkAllowed.take(MAX_NET_ROWS).forEach { host ->
                row {
                    StRow(shortHost(host), icon = DshGlyphs.Check, sub = stringResource(R.string.st_net_allowed)) {
                        KBtn(stringResource(R.string.st_net_remove), { a.removeNetworkHost(host) }, height = 40.dp, radius = 10.dp, fontSize = 13.5.sp, horizontal = 14.dp)
                    }
                }
            }
        }
        SubNote(stringResource(R.string.st_net_note))

        GLabel(stringResource(R.string.st_sessions))
        Gl {
            row { StRow(stringResource(R.string.st_compress), icon = DshGlyphs.Flow, value = stringResource(R.string.st_compress_auto)) }
            row {
                StRow(
                    title = stringResource(R.string.st_workspace),
                    icon = DshGlyphs.Folder,
                    value = stringResource(if (ui.workspaceShared) R.string.st_ws_shared else R.string.st_ws_private),
                    chevron = true,
                    onClick = { go(StPage.Storage) },
                )
            }
        }

        GLabel(stringResource(R.string.st_agent_ext_group))
        Gl {
            row { StRow(stringResource(R.string.st_subagents), icon = DshGlyphs.Cpu, value = subagentsCount(ui.subagents), chevron = true, onClick = { go(StPage.Subagents) }) }
            row { StRow(stringResource(R.string.st_hooks), icon = DshGlyphs.Bolt, value = hooksCount(ui.hooks), chevron = true, onClick = { go(StPage.Hooks) }) }
            row { StRow(stringResource(R.string.st_skills), icon = DshGlyphs.Book, value = skillsCount(ui.skills), chevron = true, onClick = { go(StPage.Skills) }) }
        }
        InstructionsGroup(ui.instructions, onInstruction)
        AgentLimitsGroup(ui.limits, onLimit)
        WebSearchPart(ui, a, toast, onLimit) { go(StPage.Models) }
    }
}

@Composable
private fun WebSearchPart(
    ui: SettingsUi,
    a: SettingsActions,
    toast: ToastState,
    onLimit: (com.dsh.core.data.AgentLimit) -> Unit,
    onKey: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val state = ui.webSearch
    var api by remember(state) { mutableStateOf<Boolean?>(null) }
    var send by remember(state) { mutableStateOf<Boolean?>(null) }
    val apiOn = stringResource(R.string.st_web_api_toast_on)
    val apiOff = stringResource(R.string.st_web_api_toast_off)
    val sendOn = stringResource(R.string.st_web_send_toast_on)
    val sendOff = stringResource(R.string.st_web_send_off)
    val failed = stringResource(R.string.st_web_failed)
    WebSearchGroup(
        state?.copy(useApi = api ?: state.useApi, sendQuestion = send ?: state.sendQuestion),
        ui.limits,
        ui.keyLast4,
        onApi = { on ->
            api = on
            scope.launch {
                val ok = runSuspendCatching { a.setWebSearchApi(on) }.getOrDefault(false)
                if (!ok) api = null
                toast.show(if (!ok) failed else if (on) apiOn else apiOff)
            }
        },
        onSend = { on ->
            send = on
            scope.launch {
                val ok = runSuspendCatching { a.setWebSendQuestion(on) }.getOrDefault(false)
                if (!ok) send = null
                toast.show(if (!ok) failed else if (on) sendOn else sendOff)
            }
        },
        onOpen = onLimit,
        onKey = onKey,
    )
    DirectWebSearchGroup(ui, a, toast)
    ImageGenProviderGroup(ui, a)
}

internal fun isValidDirectSearchUrl(url: String): Boolean =
    PublicNetGuard.validateRemoteHttpUrl(url.trim(), allowLoopback = false) != null

@Composable
private fun DirectWebSearchGroup(ui: SettingsUi, a: SettingsActions, toast: ToastState) {
    var provider by remember(ui.directSearchProvider) { mutableStateOf(ui.directSearchProvider) }
    var customUrl by remember(ui.directSearchCustomUrl) { mutableStateOf(ui.directSearchCustomUrl) }
    val saved = stringResource(R.string.w6_st_ds_saved)
    val invalidUrl = stringResource(R.string.w6_st_ds_url_invalid)
    val options = listOf(
        "DEEPSEEK_SEARCH" to R.string.w6_st_ds_deepseek,
        "PERPLEXITY" to R.string.w6_st_ds_perplexity,
        "EXA" to R.string.w6_st_ds_exa,
        "TAVILY" to R.string.w6_st_ds_tavily,
        "CUSTOM_SEARXNG" to R.string.w6_st_ds_searxng,
    )
    GLabel(stringResource(R.string.w6_st_direct_search))
    Gl(Modifier.selectableGroup()) {
        options.forEach { (id, titleRes) ->
            row {
                Rad(stringResource(titleRes), null, provider == id) {
                    provider = id
                    val clean = customUrl.trim()
                    if (id != "CUSTOM_SEARXNG") {
                        a.setDirectWebSearch(id, clean)
                        toast.show(saved)
                    } else if (isValidDirectSearchUrl(clean)) {
                        a.setDirectWebSearch(id, clean)
                        toast.show(saved)
                    }
                }
            }
        }
    }
    if (provider == "CUSTOM_SEARXNG") {
        Spacer(Modifier.height(10.dp))
        Field(
            value = customUrl,
            onChange = { customUrl = it },
            placeholder = stringResource(R.string.w6_st_ds_url_hint),
            keyboard = KeyboardType.Uri,
            trailing = {
                KBtn(
                    text = stringResource(R.string.st_save),
                    onClick = {
                        val clean = customUrl.trim()
                        if (isValidDirectSearchUrl(clean)) {
                            a.setDirectWebSearch(provider, clean)
                            toast.show(saved)
                        } else {
                            toast.show(invalidUrl)
                        }
                    },
                    kind = BtnKind.Primary,
                    height = 40.dp,
                    radius = 10.dp,
                    fontSize = 13.5.sp,
                    horizontal = 12.dp,
                )
            },
        )
    }
    SubNote(stringResource(R.string.w6_st_direct_search_note))
}

@Composable
private fun ImageGenProviderGroup(ui: SettingsUi, a: SettingsActions) {
    val normalized = if (ui.imageGenProvider.equals("GEMINI", ignoreCase = true)) {
        "GEMINI_IMAGEN"
    } else {
        ui.imageGenProvider
    }
    var selected by remember(normalized) { mutableStateOf(normalized) }
    val options = listOf(
        "OPENAI" to stringResource(R.string.w6_st_imggen_openai),
        "GEMINI_IMAGEN" to stringResource(R.string.w6_st_imggen_gemini),
        "OPENROUTER" to stringResource(R.string.w6_st_imggen_openrouter),
    )
    GLabel(stringResource(R.string.w6_st_imggen))
    StChips(
        options = options.map { it.second },
        selected = options.indexOfFirst { it.first == selected }.coerceAtLeast(0),
        onSelect = { idx ->
            val next = options[idx].first
            selected = next
            a.setImageGenProvider(next)
        },
    )
}
