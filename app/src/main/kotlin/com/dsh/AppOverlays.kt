package com.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.bridge.BridgeNativeCompanion
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshDialog
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.model.ChatMode
import com.dsh.core.model.SessionInfo
import kotlinx.serialization.json.JsonObject

/** Подсказка снизу «Можно установить нативный компаньон». */
@Composable
internal fun CompanionAvailableCard(
    companion: BridgeNativeCompanion,
    modifier: Modifier = Modifier,
    onGoInstall: () -> Unit,
    onIgnore: () -> Unit,
) {
    // Карточка в стиле DSH: у установленного плагина есть нативная часть (APK) со своими экранами.
    com.dsh.core.designsystem.kit.StCard(modifier.shadow(12.dp, RoundedCornerShape(22.dp))) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            com.dsh.core.designsystem.kit.Gic(com.dsh.core.designsystem.DshGlyphs.Puzzle, com.dsh.core.designsystem.kit.Tone.Plain)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.companion_available_title, companion.name ?: companion.pluginId), style = com.dsh.core.designsystem.Dsh.type.bodyMedium, color = com.dsh.core.designsystem.Dsh.colors.t1)
                Text(stringResource(R.string.companion_available_desc), style = com.dsh.core.designsystem.Dsh.type.footnote, color = com.dsh.core.designsystem.Dsh.colors.t3)
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            com.dsh.core.designsystem.kit.KBtn(stringResource(R.string.companion_ignore), onIgnore, Modifier.weight(1f), horizontal = 10.dp)
            com.dsh.core.designsystem.kit.KBtn(stringResource(R.string.companion_go_install), onGoInstall, Modifier.weight(1f), kind = com.dsh.core.designsystem.kit.BtnKind.Primary, horizontal = 10.dp)
        }
    }
}

/** Веб-интерфейс плагина во весь экран и нативные окна компаньонов. */
@Composable
internal fun PluginIslandOverlays() {
    if (com.deepseek.dsh.plugin.nativesdk.slots.SlotRegistry
            .resolve(com.deepseek.dsh.plugin.nativesdk.slots.NativeSlot.WEB_ISLAND_FULL)
            .isNotEmpty()
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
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
            .statusBarsPadding(),
    ) {
        com.dsh.plugin.nativehost.NativeSlot(
            slot = com.deepseek.dsh.plugin.nativesdk.slots.NativeSlot.PLUGIN_OVERLAY,
            spec = JsonObject(emptyMap()),
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** Окно входа: войти в аккаунт или добавить API-ключ (в «Настройках → Модели»). */
@Composable
internal fun SignInDialogs(
    showSignIn: Boolean,
    onDismissSignIn: () -> Unit,
    onAddKey: () -> Unit,
    onSignIn: () -> Unit,
) {
    if (showSignIn) {
        com.dsh.core.designsystem.DshDialog(
            onDismiss = onDismissSignIn,
            title = stringResource(R.string.onboarding_title),
            closeLabel = stringResource(R.string.action_close),
            description = stringResource(R.string.onboarding_desc),
            footer = {
                com.dsh.core.designsystem.DshDialogButton(
                    text = stringResource(R.string.onboarding_add_key),
                    primary = false,
                    enabled = true,
                    onClick = onAddKey,
                )
                com.dsh.core.designsystem.DshDialogButton(
                    text = stringResource(R.string.onboarding_login),
                    primary = true,
                    enabled = true,
                    onClick = onSignIn,
                )
            },
        )
    }
}

/** Модальная палитра быстрого перехода `Ctrl+K` (сессии, Новый чат, Файлы, Diff Review, Терминал, Настройки). */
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
        newChatLabel, filesLabel, diffLabel, termLabel, settingsLabel,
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
                list += PaletteEntry("cmd:files", filesLabel, catWorkspace, DshGlyphs.Folder) {
                    if (ui.ideSplitActive) {
                        ui.ideRightTab = IdeRightTab.FILES
                        ui.activePage = ActivePage.CHAT
                    } else {
                        ui.activePage = ActivePage.FILES
                    }
                }
            }
            if (matches(diffLabel, "Git")) {
                list += PaletteEntry("cmd:diff", diffLabel, "Git", DshGlyphs.Eye) {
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
                        ui.ideRightTab = IdeRightTab.TERMINAL
                        ui.activePage = ActivePage.CHAT
                    } else {
                        ui.activePage = ActivePage.TERMINAL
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
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.s2)
                    .border(1.dp, c.line, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(DshGlyphs.Search, contentDescription = null, tint = c.t3, modifier = Modifier.size(16.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(searchHint, color = c.t3, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = Dsh.type.body.copy(color = c.t1),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .semantics { contentDescription = searchHint },
                    )
                }
            }
            if (entries.isEmpty()) {
                Text(
                    text = stringResource(R.string.ide_palette_empty),
                    color = c.t3,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(entries, key = { it.id }) { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(role = Role.Button) {
                                    item.onPick()
                                    onDismiss()
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(item.icon, contentDescription = null, tint = c.accent, modifier = Modifier.size(18.dp))
                            Text(
                                text = item.title,
                                color = c.t1,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(text = item.sub, color = c.t3, fontSize = 12.sp, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }
}
