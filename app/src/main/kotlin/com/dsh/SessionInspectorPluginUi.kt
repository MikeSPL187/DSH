package com.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshCodeBlock
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.designsystem.DshTextInput
import com.dsh.core.designsystem.LocalScreenLocked
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.protocol.SessionRawFrame
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Нативный интерфейс плагина «Инструменты разработчика» (`38-3`) в Дизайн-системе 2.0:
 * вкладки `DshTabs` («Сырые данные» / «Диагностика NodeJS»), поиск `DshTextInput`,
 * плоский журнал кадров с раскрытием `DshCodeBlock` полностью на токенах `Dsh.colors`.
 */
internal object SessionInspectorPluginUi {
    /** Profile bundle, при котором появляется вход в отладку (inspector + session-inspector). */
    const val BUNDLE = "@deepseek-ai/dsh-experimental-inspector-profile"

    @Composable
    fun Overlay(
        frames: List<SessionRawFrame>,
        sessionId: String?,
        onDismiss: () -> Unit,
    ) {
        val c = Dsh.colors
        var tab by remember { mutableIntStateOf(0) }
        val tabs = listOf(
            stringResource(R.string.inspector_raw_data),
            stringResource(R.string.inspector_node_diagnostics),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(c.bg)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = DshSpace.screenMargin),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (tab == 0) stringResource(R.string.inspector_session_diagnostics) else stringResource(R.string.inspector_node_diagnostics),
                            style = Dsh.type.itemTitle,
                            color = c.ink,
                        )
                        Text(
                            text = if (tab == 0) {
                                stringResource(R.string.inspector_session_desc)
                            } else {
                                stringResource(R.string.plr_inspector_devtools_mobile_hint)
                            },
                            style = Dsh.type.caption,
                            color = c.muted,
                        )
                    }
                    DshIconButton(
                        icon = DshGlyphs.X,
                        contentDescription = stringResource(R.string.inspector_close),
                        tint = c.soft,
                        onClick = onDismiss,
                    )
                }
                DshTabs(
                    tabs = tabs,
                    selectedIndex = tab,
                    onSelect = { tab = it },
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                if (tab == 1) {
                    NodeJsDevToolsPane(modifier = Modifier.weight(1f))
                } else {
                    RawDataContent(frames = frames, sessionId = sessionId, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/** Вкладка сырых данных DS 2.0: номер, тип, время UTC, данные; фильтр по типу. */
@Composable
private fun RawDataContent(frames: List<SessionRawFrame>, sessionId: String?, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    var filter by remember { mutableStateOf("") }
    var expandedIndex by remember { mutableStateOf<Int?>(null) }
    val keyword = filter.trim().trim('*').lowercase(Locale.US)
    val matched = remember(frames, keyword) {
        if (keyword.isEmpty()) frames else frames.filter { it.type.lowercase(Locale.US).contains(keyword) }
    }
    val timeFormat = remember {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    }
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DshTextInput(
                value = filter,
                onValueChange = { filter = it },
                placeholder = stringResource(R.string.inspector_filter_hint),
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (keyword.isEmpty()) pluralStringResource(R.plurals.inspector_total_count, frames.size, frames.size) else "${matched.size}/${frames.size}",
                style = Dsh.type.caption,
                color = c.muted,
            )
        }
        Spacer(Modifier.height(10.dp))
        when {
            sessionId.isNullOrBlank() -> DshNote(text = stringResource(R.string.inspector_no_session), kind = DshNoteKind.Neutral)
            frames.isEmpty() -> DshNote(text = stringResource(R.string.inspector_no_records), kind = DshNoteKind.Neutral)
            matched.isEmpty() -> DshNote(text = stringResource(R.string.inspector_no_match_filter), kind = DshNoteKind.Neutral)
            else -> BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val wide = maxWidth >= 420.dp
                Column(modifier = Modifier.fillMaxSize()) {
                    if (wide) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(stringResource(R.string.inspector_seq), style = Dsh.type.sectionLabel, color = c.muted, modifier = Modifier.width(40.dp))
                            Text(stringResource(R.string.inspector_type), style = Dsh.type.sectionLabel, color = c.muted, modifier = Modifier.width(96.dp))
                            Text(stringResource(R.string.inspector_time_utc), style = Dsh.type.sectionLabel, color = c.muted, modifier = Modifier.widthIn(min = 98.dp))
                            Text(stringResource(R.string.inspector_data), style = Dsh.type.sectionLabel, color = c.muted, modifier = Modifier.weight(1f))
                        }
                        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                    }
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(bottom = 24.dp),
                    ) {
                        itemsIndexed(matched, key = { _, frame -> frame.index }) { idx, frame ->
                            val open = expandedIndex == frame.index
                            val formattedTime = timeFormat.format(Date(frame.timestamp))
                            if (idx > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 44.dp)
                                    .clickable(role = Role.Button) { expandedIndex = if (open) null else frame.index }
                                    .padding(vertical = 8.dp),
                                verticalArrangement = Arrangement.Center,
                            ) {
                                if (wide) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = frame.index.toString(),
                                            color = c.muted,
                                            fontFamily = DshFonts.mono,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.width(40.dp),
                                        )
                                        Text(
                                            text = frame.type,
                                            color = c.ink,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.width(96.dp),
                                        )
                                        Text(
                                            text = formattedTime,
                                            color = c.muted,
                                            fontFamily = DshFonts.mono,
                                            fontSize = 10.5.sp,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.widthIn(min = 98.dp),
                                        )
                                        Text(
                                            text = frame.text,
                                            color = c.soft,
                                            fontSize = 11.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = "#${frame.index}",
                                            color = c.muted,
                                            fontFamily = DshFonts.mono,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                        Text(
                                            text = frame.type,
                                            color = c.ink,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = formattedTime,
                                            color = c.muted,
                                            fontFamily = DshFonts.mono,
                                            fontSize = 10.5.sp,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                    if (!open) {
                                        Text(
                                            text = frame.text,
                                            color = c.soft,
                                            fontSize = 11.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
                                        )
                                    }
                                }
                                if (open) {
                                    Spacer(Modifier.height(8.dp))
                                    DshCodeBlock(
                                        code = frame.text,
                                        title = "${frame.type} · $formattedTime",
                                        language = "json",
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Вход в полноэкранную панель отладки с обязательной проверкой блокировки экрана (`LockedContentTest`).
 */
@Composable
fun SessionInspectorOverlayDialog(
    frames: List<SessionRawFrame>,
    sessionId: String?,
    onDismiss: () -> Unit,
) {
    if (LocalScreenLocked.current || ScreenLockState.locked) return
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        com.dsh.core.designsystem.NoWindowDim()
        SessionInspectorPluginUi.Overlay(
            frames = frames,
            sessionId = sessionId,
            onDismiss = onDismiss,
        )
    }
}
