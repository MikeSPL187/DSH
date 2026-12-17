package com.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.core.bridge.BridgeNativeCompanion
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCard
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshDialog
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.LocalScreenLocked
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.model.ChatMode
import com.dsh.core.model.SessionInfo
import kotlinx.serialization.json.JsonObject

/** Подсказка «Доступен плагин» (`63-4`): нативный компаньон для установленного JS-плагина. */
@Composable
internal fun CompanionAvailableCard(
    companion: BridgeNativeCompanion,
    modifier: Modifier = Modifier,
    onGoInstall: () -> Unit,
    onIgnore: () -> Unit,
) {
    if (LocalScreenLocked.current || ScreenLockState.locked) return
    val c = Dsh.colors
    DshCard(modifier = modifier, padding = 16.dp) {
        DshBox(padding = 14.dp) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                    Icon(DshGlyphs.Puzzle, contentDescription = null, modifier = Modifier.size(20.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.companion_available_title, companion.name ?: companion.pluginId),
                        style = Dsh.type.itemTitle,
                        color = c.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.companion_catalog_sub),
                        style = Dsh.type.footnote,
                        color = c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = stringResource(R.string.companion_available_desc),
            style = Dsh.type.callout,
            color = c.soft,
        )
        Spacer(Modifier.height(14.dp))
        val ignoreLabel = stringResource(R.string.companion_ignore)
        val installLabel = stringResource(R.string.companion_go_install)
        com.dsh.core.designsystem.DshAdaptiveButtonPair(
            firstLabel = ignoreLabel,
            secondLabel = installLabel,
            first = { mod ->
                DshButton(
                    text = ignoreLabel,
                    onClick = onIgnore,
                    kind = DshButtonKind.Ghost,
                    modifier = mod,
                )
            },
            second = { mod ->
                DshButton(
                    text = installLabel,
                    onClick = onGoInstall,
                    kind = DshButtonKind.Primary,
                    modifier = mod,
                )
            },
        )
    }
}

/** Веб-интерфейс плагина во весь экран и нативные окна компаньонов. */
@Composable
internal fun PluginIslandOverlays() {
    if (LocalScreenLocked.current || ScreenLockState.locked) return
    if (com.deepseek.dsh.plugin.nativesdk.slots.SlotRegistry
            .resolve(com.deepseek.dsh.plugin.nativesdk.slots.NativeSlot.WEB_ISLAND_FULL)
            .isNotEmpty()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            com.dsh.plugin.nativehost.NativeSlot(
                slot = com.deepseek.dsh.plugin.nativesdk.slots.NativeSlot.WEB_ISLAND_FULL,
                spec = JsonObject(emptyMap()),
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        com.dsh.plugin.nativehost.NativeSlot(
            slot = com.deepseek.dsh.plugin.nativesdk.slots.NativeSlot.PLUGIN_OVERLAY,
            spec = JsonObject(emptyMap()),
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** Лист «Подключите модель» (`64-2`): войти в аккаунт или добавить API-ключ. */
@Composable
internal fun SignInDialogs(
    showSignIn: Boolean,
    onDismissSignIn: () -> Unit,
    onAddKey: () -> Unit,
    onSignIn: () -> Unit,
) {
    if (!showSignIn) return
    val c = Dsh.colors
    DshDialog(
        onDismiss = onDismissSignIn,
        title = stringResource(R.string.onboarding_title),
        closeLabel = stringResource(R.string.action_close),
        description = stringResource(R.string.onboarding_desc),
        content = {
            DshBox {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                        Icon(DshGlyphs.Spark, contentDescription = null, modifier = Modifier.size(20.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text("DeepSeek", style = Dsh.type.itemTitle, color = c.ink)
                        Text(stringResource(R.string.signin_provider_sub), style = Dsh.type.footnote, color = c.muted)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            DshButton(
                text = stringResource(R.string.onboarding_login),
                onClick = onSignIn,
                kind = DshButtonKind.Primary,
                icon = DshGlyphs.User,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            DshButton(
                text = stringResource(R.string.onboarding_add_key),
                onClick = onAddKey,
                kind = DshButtonKind.Ghost,
                icon = DshGlyphs.Key,
                modifier = Modifier.fillMaxWidth(),
            )
        },
    )
}

/** Модальная палитра быстрого перехода `Ctrl+K` (`41-1` и пустой результат `57-3`). */
@Composable
internal fun IdeCommandPaletteDialog(
    ui: AppUiState,
    sessions: List<SessionInfo>,
    directSessions: List<SessionInfo>,
    terminalSupported: Boolean,
    onDismiss: () -> Unit,
    onStopDirect: () -> Unit = {},
) {
    val c = Dsh.colors
    var query by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    val newChatLabel = stringResource(R.string.widget_new_chat)
    val filesLabel = stringResource(R.string.ide_tab_files)
    val diffLabel = stringResource(R.string.ide_tab_diff)
    val termLabel = stringResource(R.string.ide_tab_terminal)
    val browserLabel = stringResource(R.string.ide_open_browser_cmd)
    val settingsLabel = stringResource(com.dsh.feature.settings.R.string.st_title)
    val catChat = stringResource(R.string.ide_palette_cat_chat)
    val catWorkspace = stringResource(R.string.ide_palette_cat_workspace)
    val catApp = stringResource(R.string.ide_palette_cat_app)
    val catDirect = stringResource(R.string.ide_palette_cat_direct)
    val catAgent = stringResource(R.string.ide_palette_cat_agent)
    val searchHint = stringResource(R.string.ide_palette_hint)

    data class PaletteEntry(val id: String, val title: String, val sub: String, val icon: ImageVector, val onPick: () -> Unit)

    val entries = remember(
        query, sessions, directSessions, ui.effectiveCodingMode, ui.ideSplitActive, terminalSupported,
        newChatLabel, filesLabel, diffLabel, termLabel, browserLabel, settingsLabel,
        catChat, catWorkspace, catApp, catDirect, catAgent,
    ) {
        val q = query.trim()
        fun matches(title: String, sub: String): Boolean =
            q.isEmpty() || title.contains(q, ignoreCase = true) || sub.contains(q, ignoreCase = true)

        val list = mutableListOf<PaletteEntry>()
        if (matches(newChatLabel, catChat)) {
            list += PaletteEntry("cmd:new", newChatLabel, catChat, DshGlyphs.New) {
                onStopDirect()
                if (ui.chatMode == ChatMode.INCOGNITO) {
                    IncognitoStore.clear()
                    ui.chatMode = ChatMode.DIRECT
                }
                ui.selectedSessionId = null
                ui.activeDirectQuote = null
                ui.activePage = ActivePage.CHAT
            }
        }
        if (ui.effectiveCodingMode) {
            if (matches(filesLabel, catWorkspace)) {
                list += PaletteEntry("cmd:files", filesLabel, "Ctrl P", DshGlyphs.Folder) {
                    if (ui.ideSplitActive) {
                        ui.selectNavTab(NavTab.FILES)
                    } else {
                        ui.activePage = ActivePage.FILES
                    }
                }
            }
            if (matches(diffLabel, "Git")) {
                list += PaletteEntry("cmd:diff", diffLabel, "Git", DshGlyphs.GitCompare) {
                    if (ui.ideSplitActive) {
                        ui.ideRightTab = IdeRightTab.DIFF_REVIEW
                        ui.activePage = ActivePage.CHAT
                    } else {
                        ui.filesOpenDiffReviewTick += 1
                        ui.activePage = ActivePage.FILES
                    }
                }
            }
            if (terminalSupported && matches(termLabel, "Ctrl+`")) {
                list += PaletteEntry("cmd:term", termLabel, "Ctrl+`", DshGlyphs.Term) {
                    if (ui.ideSplitActive) {
                        ui.selectNavTab(NavTab.TERMINAL)
                    } else {
                        ui.activePage = ActivePage.TERMINAL
                    }
                }
            }
            if (matches(browserLabel, catWorkspace)) {
                list += PaletteEntry("cmd:browser", browserLabel, catWorkspace, DshGlyphs.Globe) {
                    if (ui.ideSplitActive) {
                        ui.ideRightTab = IdeRightTab.BROWSER
                        ui.activePage = ActivePage.CHAT
                    } else {
                        ui.browser = BrowserTarget("http://127.0.0.1:5173")
                    }
                }
            }
        }
        if (matches(settingsLabel, catApp)) {
            list += PaletteEntry("cmd:settings", settingsLabel, catApp, DshGlyphs.Gear) {
                ui.activePage = ActivePage.SETTINGS
            }
        }
        directSessions
            .asSequence()
            .filter { s -> matches(s.title.ifBlank { s.sessionId }, catDirect) }
            .take(20)
            .forEach { s ->
                list += PaletteEntry("direct:${s.sessionId}", s.title.ifBlank { s.sessionId }, catDirect, DshGlyphs.Msg) {
                    ui.chatMode = ChatMode.DIRECT
                    ui.selectedSessionId = s.sessionId
                    ui.activePage = ActivePage.CHAT
                }
            }
        sessions
            .asSequence()
            .filter { s -> matches(s.title.ifBlank { s.sessionId }, catAgent) }
            .take(30)
            .forEach { s ->
                list += PaletteEntry("agent:${s.sessionId}", s.title.ifBlank { s.sessionId }, catAgent, DshGlyphs.Code) {
                    ui.chatMode = ChatMode.AGENT
                    ui.escalatedToAgent = true
                    ui.selectedSessionId = s.sessionId
                    ui.activePage = ActivePage.CHAT
                }
            }
        list
    }

    DshDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.ide_palette_title),
        closeLabel = stringResource(R.string.action_cancel),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = DshSpace.inputHeight)
                    .clip(RoundedCornerShape(DshSpace.inputRadius))
                    .background(c.low)
                    .border(1.dp, c.line, RoundedCornerShape(DshSpace.inputRadius))
                    .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(DshGlyphs.Search, contentDescription = null, tint = c.muted, modifier = Modifier.size(18.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(searchHint, color = c.muted, style = Dsh.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = Dsh.type.body.copy(color = c.ink),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .semantics { contentDescription = searchHint },
                    )
                }
                if (query.isNotEmpty()) {
                    DshIconButton(
                        icon = DshGlyphs.X,
                        contentDescription = stringResource(R.string.ide_palette_clear),
                        tint = c.muted,
                        onClick = { query = "" },
                    )
                }
            }
            if (entries.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                        Icon(DshGlyphs.CircleX, contentDescription = null, modifier = Modifier.size(20.dp))
                    }
                    Text(
                        text = stringResource(R.string.ide_palette_empty),
                        style = Dsh.type.itemTitle,
                        color = c.ink,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.ide_palette_empty_hint),
                        style = Dsh.type.footnote,
                        color = c.muted,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(6.dp))
                    DshButton(
                        text = stringResource(R.string.ide_palette_clear),
                        onClick = { query = "" },
                        kind = DshButtonKind.Ghost,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                DshFlatRows {
                    entries.forEach { item ->
                        row {
                            DshRow2(
                                title = item.title,
                                icon = item.icon,
                                trailingText = item.sub,
                                dense = true,
                                onClick = {
                                    item.onPick()
                                    onDismiss()
                                },
                            )
                        }
                    }
                }
            }
        }
        },
    )
}
