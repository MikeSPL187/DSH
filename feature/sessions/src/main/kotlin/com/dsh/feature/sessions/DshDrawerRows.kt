package com.dsh.feature.sessions

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.rememberAnimationsReduced
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

@Composable
internal fun DrawerSearchField(
    query: String,
    onQuery: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    var armed by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    var focusRequestTick by remember { mutableIntStateOf(0) }
    val requester = remember { FocusRequester() }
    LaunchedEffect(focusRequestTick) {
        if (focusRequestTick > 0 && armed) requester.requestFocus()
    }
    val armAndFocus = {
        armed = true
        focusRequestTick += 1
    }
    val desc = stringResource(R.string.dw2_search_messages_hint)
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = DshSpace.inputHeight)
            .clip(shape)
            .background(c.low)
            .border(if (focused) 1.5.dp else 1.dp, if (focused) c.accent else c.line, shape)
            .padding(start = 14.dp, end = if (query.isNotEmpty()) 4.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .weight(1f)
                .heightIn(min = DshSpace.inputHeight)
                .then(if (armed) Modifier.pointerInput(Unit) { detectTapGestures { armAndFocus() } } else Modifier),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Icon(DshGlyphs.Search, null, tint = c.muted, modifier = Modifier.size(18.dp))
                BasicTextField(
                    value = query,
                    onValueChange = onQuery,
                    singleLine = true,
                    textStyle = Dsh.type.body.copy(color = c.ink),
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier
                        .weight(1f)
                        .then(if (armed) Modifier.semantics { contentDescription = desc } else Modifier.clearAndSetSemantics {})
                        .focusRequester(requester)
                        .focusProperties { canFocus = armed }
                        .onFocusChanged {
                            focused = it.isFocused
                            if (!it.isFocused && armed && query.isEmpty()) armed = false
                        },
                    decorationBox = { inner ->
                        if (query.isEmpty()) {
                            Text(desc, style = Dsh.type.body, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        inner()
                    },
                )
            }
            if (!armed) {
                Box(
                    Modifier
                        .matchParentSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClickLabel = desc,
                            onClick = armAndFocus,
                        )
                        .semantics { contentDescription = desc },
                )
            }
        }
        if (query.isNotEmpty()) {
            DshIconButton(
                icon = DshGlyphs.X,
                contentDescription = stringResource(R.string.dw_clear),
                tint = c.muted,
                onClick = { onQuery("") },
            )
        }
    }
}

/** Пустой список чатов (`42-1` Дизайн-системы 2.0). */
@Composable
fun EmptySessionsView(
    onNew: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
            Icon(DshGlyphs.Chats, contentDescription = null, tint = c.accent, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = stringResource(R.string.dw2_empty_title),
            style = Dsh.type.title,
            color = c.ink,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.dw2_empty_body),
            style = Dsh.type.body,
            color = c.soft,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        DshButton(
            text = stringResource(R.string.dw2_folder_new_chat),
            onClick = onNew,
            kind = DshButtonKind.Primary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun Modifier.drawerRise(index: Int, animate: Boolean = true): Modifier {
    val reduced = rememberAnimationsReduced()
    val shouldAnimate = remember(reduced) { animate && !reduced }
    if (!shouldAnimate) return this
    val p = remember { Animatable(0f) }
    val clamped = index.coerceIn(0, 10)
    LaunchedEffect(Unit) {
        delay(clamped * 14L)
        p.animateTo(1f, DshMotion.swapSpec(false))
    }
    return graphicsLayer {
        alpha = p.value
        translationY = (1f - p.value) * 4.dp.toPx()
    }
}

@Composable
internal fun DLink(
    icon: ImageVector,
    title: String,
    count: String?,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    attention: String? = null,
    onClick: () -> Unit,
) {
    val c = Dsh.colors
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = DshSpace.denseRowMin)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(icon, null, tint = if (accent) c.accent else c.soft, modifier = Modifier.size(21.dp))
            Text(
                text = title,
                style = Dsh.type.rowTitle,
                color = if (accent) c.accent else c.ink,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (attention != null) {
                DshTag(text = attention, bg = c.amberSoft, ink = c.warn)
            } else if (count != null) {
                Text(count, style = Dsh.type.footnote, color = c.muted)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

@Composable
internal fun Group(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        style = Dsh.type.sectionLabel,
        color = Dsh.colors.muted,
        modifier = modifier.padding(top = 16.dp, bottom = 6.dp).semantics { heading() },
    )
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun SessRow(
    s: DrawerSession,
    on: Boolean,
    snippet: String?,
    onSelect: (String) -> Unit,
    onMenu: ((DrawerSession) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val menuLabel = stringResource(R.string.dw_session_actions)
    val metaSubtitle = when {
        s.waiting -> stringResource(R.string.dw_waiting) to c.warn
        s.running -> stringResource(R.string.dw_running) to c.accent
        s.branchCount > 1 -> {
            val variants = pluralStringResource(R.plurals.dw2_variants_count, s.branchCount, s.branchCount)
            val prefix = s.projectName.takeIf { it.isNotBlank() }
            (if (prefix != null) "$prefix · $variants" else variants) to c.muted
        }
        !snippet.isNullOrBlank() -> snippet to c.muted
        s.isDirectChat -> stringResource(R.string.dw2_direct_chat) to c.muted
        s.projectName.isNotBlank() -> "${s.projectName} · ${stringResource(R.string.dw2_agent_badge)}" to c.muted
        else -> null to c.muted
    }
    val (line, color) = metaSubtitle
    val leadingIcon = when {
        s.pinned -> DshGlyphs.Pin
        s.running || s.waiting -> DshGlyphs.Bot
        else -> DshGlyphs.MsgSquare
    }
    val clickMod = if (onMenu != null) {
        Modifier.combinedClickable(
            onClick = { onSelect(s.id) },
            onLongClick = { onMenu(s) },
            onLongClickLabel = menuLabel,
            role = Role.Button,
        )
    } else {
        Modifier.clickable(role = Role.Button) { onSelect(s.id) }
    }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = DshSpace.rowMin)
            .then(if (on) Modifier.clip(RoundedCornerShape(DshSpace.chipRadius)).background(c.blueSoft) else Modifier)
            .then(clickMod)
            .semantics { selected = on }
            .padding(horizontal = if (on) 10.dp else 0.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = leadingIcon,
            contentDescription = null,
            tint = when {
                on -> c.accent
                s.waiting -> c.warn
                s.running -> c.accent
                else -> c.soft
            },
            modifier = Modifier.size(20.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = s.title,
                style = Dsh.type.rowTitle,
                color = if (on) c.accent else c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (line != null) Row(verticalAlignment = Alignment.CenterVertically) {
                if (s.waiting || s.running) {
                    val pulse = if (on && s.running && !reduced) {
                        val t = rememberInfiniteTransition(label = "sd")
                        t.animateFloat(1f, 0.55f, infiniteRepeatable(tween(550), RepeatMode.Reverse), label = "s").value
                    } else 1f
                    Box(Modifier.padding(end = 6.dp).size(6.dp).graphicsLayer { scaleX = pulse; scaleY = pulse }.clip(CircleShape).background(color))
                }
                Text(line, style = Dsh.type.footnote, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (s.tags.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    s.tags.take(3).forEach { tag -> DshTag(text = "#${tag.trimStart('#')}", bg = c.low, ink = c.soft) }
                }
            }
        }
        if (s.time.isNotBlank()) {
            Text(s.time, style = Dsh.type.caption, color = c.muted, maxLines = 1)
        }
    }
}

private val drawerTimeFormatters = ConcurrentHashMap<Pair<String, Locale>, DateTimeFormatter>()

private fun cachedDrawerFormatter(pattern: String, locale: Locale): DateTimeFormatter =
    drawerTimeFormatters.computeIfAbsent(pattern to locale) { (p, loc) ->
        DateTimeFormatter.ofPattern(p, loc)
    }

/** Время в строке сессии, как `.tm`: сегодня и вчера — «09:20», на этой неделе — «пн», раньше — «12 окт» (`OPT-23`). */
fun drawerTime(updatedAt: Long, now: Long = System.currentTimeMillis(), locale: Locale = Locale.getDefault()): String {
    if (updatedAt <= 0L) return ""
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
    val pattern = when {
        updatedAt >= today - 24L * 60 * 60 * 1000 -> "HH:mm"
        updatedAt >= today - 6L * 24 * 60 * 60 * 1000 -> "EEE"
        else -> "d MMM"
    }
    val zoned = Instant.ofEpochMilli(updatedAt).atZone(zone)
    return cachedDrawerFormatter(pattern, locale).format(zoned).trimEnd('.').lowercase(locale)
}
