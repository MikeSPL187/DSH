package com.dsh.feature.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.pressScale
import com.dsh.core.designsystem.rememberAnimationsReduced
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageRole
import kotlinx.coroutines.launch

// Лента чата из прототипа: `.msg-user`, `.msg-ai`, `.work` с шагами `.step` и карточками `.tool`.

/** Пузырь пользователя `.msg-user`: до 82 % ширины, s2, радиусы 22/22/6/22. */
@Composable
fun UserBubble(text: String, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null, failureReason: String? = null) {
    val c = Dsh.colors
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            Box(
                Modifier.align(Alignment.CenterEnd).widthIn(max = (maxWidth * 0.82f).coerceAtMost(560.dp))
                    .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 5.dp, bottomStart = 18.dp))
                    .background(c.low).padding(horizontal = 15.dp, vertical = 11.dp),
            ) {
                // Ссылки «@» — как в поле ввода: сессия — «@название», путь — акцентом; секреты — «••••» и 4 символа.
                val highlightQuery = LocalSearchHighlightQuery.current
                val shown = remember(text, c, highlightQuery) {
                    val base = MentionTransformation(
                        fileStyle = androidx.compose.ui.text.SpanStyle(color = c.accent),
                        sessionStyle = androidx.compose.ui.text.SpanStyle(color = c.ok, fontWeight = FontWeight.Medium),
                    ).filter(androidx.compose.ui.text.AnnotatedString(SecretMask.mask(text))).text
                    highlightAnnotatedString(base, highlightQuery, c.accentSoft)
                }
                Text(shown, style = Dsh.type.body, color = c.ink)
            }
        }
        // Host не принял сообщение: пометка и «Повторить» (кнопка как `.nb-btn` полосы «Нет соединения»).
        if (onRetry != null) Row(
            Modifier.padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(DshGlyphs.xs("alert"), null, tint = c.danger, modifier = Modifier.size(15.dp))
            Text(failureReason ?: stringResource(R.string.chat_not_sent), modifier = Modifier.weight(1f), style = Dsh.type.footnote, color = c.danger)
            Box(
                Modifier.height(40.dp).clip(RoundedCornerShape(11.dp)).background(c.low)
                    .clickable(role = Role.Button, onClick = onRetry).padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.chat_retry_send), style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium), color = c.accent)
            }
        }
    }
}

/** Состояние блока хода работы. */
enum class WorkState { Running, Done, Stopped }

/**
 * Шапка `.work-head`: «орб» (крутится, пока агент работает; зелёная галочка — готово),
 * подпись с переливом во время работы и шеврон сворачивания.
 */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun WorkHead(state: WorkState, label: String, collapsed: Boolean, onToggle: () -> Unit, onLongPress: (() -> Unit)? = null) {
    val c = Dsh.colors
    val rot by animateFloatAsState(if (collapsed) -90f else 0f, DshMotion.snappy(), label = "chev")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp)
            .combinedClickable(remember { MutableInteractionSource() }, null, role = Role.Button, onLongClick = onLongPress, onClick = onToggle)
            .padding(top = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Orb(state)
        if (state == WorkState.Running) ShimmerText(label, Modifier.weight(1f))
        else Text(label, style = Dsh.type.callout, color = c.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Icon(DshGlyphs.Chev, null, tint = c.muted, modifier = Modifier.size(18.dp).rotate(rot))
    }
}

/** `.orb`: квадрат 22 с радиусом 7 — вращающийся кобальтовый градиент DS 2.0; готово — greenSoft с галочкой. */
@Composable
fun Orb(state: WorkState) {
    val c = Dsh.colors
    if (state != WorkState.Running) {
        Box(Modifier.size(22.dp).clip(RoundedCornerShape(7.dp)).background(if (state == WorkState.Done) c.greenSoft else c.low), contentAlignment = Alignment.Center) {
            Icon(if (state == WorkState.Done) DshGlyphs.Check else DshGlyphs.Stop, null, tint = if (state == WorkState.Done) c.ok else c.muted, modifier = Modifier.size(13.dp))
        }
        return
    }
    val reduced = rememberAnimationsReduced()
    val bg = c.bg
    val sweepColors = listOf(c.accent, c.accent2, c.accentSoft, c.accent)
    if (reduced) {
        Box(
            Modifier.size(22.dp).drawBehind {
                drawRoundRect(Brush.sweepGradient(sweepColors), cornerRadius = CornerRadius(7.dp.toPx()))
                val inset = 3.dp.toPx()
                drawRoundRect(bg, topLeft = Offset(inset, inset), size = Size(size.width - inset * 2, size.height - inset * 2), cornerRadius = CornerRadius(5.dp.toPx()))
            },
        )
        return
    }
    val t = rememberInfiniteTransition(label = "orb")
    val deg by t.animateFloat(0f, 360f, infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart), label = "deg")
    Box(
        Modifier.size(22.dp).graphicsLayer { rotationZ = deg }.drawBehind {
            drawRoundRect(Brush.sweepGradient(sweepColors), cornerRadius = CornerRadius(7.dp.toPx()))
            val inset = 3.dp.toPx()
            drawRoundRect(bg, topLeft = Offset(inset, inset), size = Size(size.width - inset * 2, size.height - inset * 2), cornerRadius = CornerRadius(5.dp.toPx()))
        },
    )
}

/** `.shimmer`: текст soft с бегущим бликом ink (статичен при «Уменьшить движение»). */
@Composable
private fun ShimmerText(text: String, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    if (rememberAnimationsReduced()) {
        Text(text = text, style = Dsh.type.callout, color = c.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)
        return
    }
    val t = rememberInfiniteTransition(label = "shim")
    val phaseState = t.animateFloat(1f, -1f, infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart), label = "p")
    val baseColor = c.soft
    val highlightColor = c.ink
    Text(
        text = text,
        style = Dsh.type.callout,
        color = baseColor,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                val w = size.width.coerceAtLeast(1f)
                val p = phaseState.value
                val brush = Brush.linearGradient(
                    0f to baseColor, 0.35f to baseColor, 0.5f to highlightColor, 0.65f to baseColor, 1f to baseColor,
                    start = Offset(w * 2f * p, 0f),
                    end = Offset(w * 2f * p + w * 2f, 0f),
                )
                drawRect(brush = brush, blendMode = BlendMode.SrcAtop)
            },
    )
}

/** Состояние шага `.step`: точка на линии слева. */
enum class StepState { Running, Ok, Warn, Plain, Danger }

/**
 * Список шагов `.steps`: отступ 30, вертикальная линия 1,5 dp на x = 10,
 * у каждого шага точка 14 dp (идёт — дышит акцентом, ok — зелёная с галочкой, warn — жёлтая).
 */
@Composable
fun Steps(steps: List<Pair<StepState, @Composable () -> Unit>>) {
    val c = Dsh.colors
    Column(
        Modifier.fillMaxWidth().drawBehind {
            val x = 10.dp.toPx()
            drawRoundRect(c.line, topLeft = Offset(x, 6.dp.toPx()), size = Size(1.5.dp.toPx(), size.height - 12.dp.toPx()), cornerRadius = CornerRadius(2.dp.toPx()))
        }.padding(start = 30.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        steps.forEach { (state, content) ->
            Box {
                Column(Modifier.fillMaxWidth()) { content() }
                StepDot(state, Modifier.padding(top = 10.dp).graphicsLayer { translationX = -26.dp.toPx() })
            }
        }
    }
}

@Composable
private fun StepDot(state: StepState, modifier: Modifier) {
    val c = Dsh.colors
    val (bg, border) = when (state) {
        StepState.Ok -> c.ok to c.ok
        StepState.Warn -> c.warn to c.warn
        StepState.Running -> c.bg to c.accent
        StepState.Danger -> c.bg to c.danger
        StepState.Plain -> c.bg to c.muted
    }
    val reduced = rememberAnimationsReduced()
    Box(modifier.size(14.dp).clip(CircleShape).background(bg).border(1.5.dp, border, CircleShape), contentAlignment = Alignment.Center) {
        when (state) {
            StepState.Ok -> Icon(DshGlyphs.Check, null, tint = c.onAccent, modifier = Modifier.size(10.dp))
            StepState.Warn -> Icon(DshGlyphs.Alert, null, tint = c.onAccent, modifier = Modifier.size(10.dp))
            StepState.Running, StepState.Danger -> {
                val dotColor = if (state == StepState.Danger) c.danger else c.accent
                if (reduced) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                } else {
                    val t = rememberInfiniteTransition(label = "breathe")
                    val s by t.animateFloat(1f, 0.55f, infiniteRepeatable(tween(550), RepeatMode.Reverse), label = "s")
                    Box(Modifier.size(6.dp).graphicsLayer { scaleX = s; scaleY = s; alpha = 0.45f + 0.55f * s }.clip(CircleShape).background(dotColor))
                }
            }
            StepState.Plain -> Unit
        }
    }
}

/**
 * Карточка инструмента `.tool` DS 2.0: иконка 28 на `low`, что делает агент,
 * аргумент моноширинным, время справа; ниже — хвост вывода `.log`.
 */
@Composable
fun ToolCard(
    icon: ImageVector,
    title: String,
    sub: String?,
    duration: String? = null,
    log: List<String> = emptyList(),
    error: Boolean = false,
    onClick: (() -> Unit)? = null,
    extra: @Composable () -> Unit = {},
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(15.dp)
    val borderColor = if (error) c.danger.copy(alpha = 0.45f) else c.line
    val iconTileBg = if (error) c.redSoft else c.low
    val iconTint = if (error) c.danger else c.soft
    val titleColor = if (error) c.danger else c.ink
    Column(Modifier.fillMaxWidth().clip(shape).background(c.bg).border(1.dp, borderColor, shape)) {
        Row(
            Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(28.dp).clip(RoundedCornerShape(9.dp)).background(iconTileBg), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = iconTint, modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium), color = titleColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!sub.isNullOrBlank()) Text(sub, style = ckMono(12.sp, 14.5.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!duration.isNullOrBlank()) Text(duration, style = Dsh.type.footnote, color = c.muted)
        }
        if (log.isNotEmpty()) LogTail(log)
        extra()
    }
}

/** `.log`: последние строки вывода, ошибки красным, успех зелёным; не выше 118 dp. */
@Composable
private fun LogTail(lines: List<String>) {
    val c = Dsh.colors
    val text = remember(lines, c.isDark) {
        buildAnnotatedString {
            lines.forEachIndexed { i, l ->
                if (i > 0) append('\n')
                val color = when {
                    ERR.containsMatchIn(l) -> c.codeDanger
                    OK.containsMatchIn(l) -> c.codeString
                    else -> null
                }
                if (color != null) withStyle(SpanStyle(color = color)) { append(l) } else append(l)
            }
        }
    }
    // Как `overflow: hidden` в CSS: текст сверху с отступом 10, лишнее срезается снизу.
    Box(
        Modifier.fillMaxWidth().heightIn(max = 118.dp).clip(androidx.compose.ui.graphics.RectangleShape).background(c.codeBlockBg)
            .drawBehind { drawRect(Color.White.copy(alpha = 0.08f), size = Size(size.width, 1.dp.toPx())) },
    ) {
        Text(
            text, style = ckMono(11.5.sp, 18.4.sp), color = c.codeInk, softWrap = false, overflow = TextOverflow.Clip,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp)
                .wrapContentHeight(Alignment.Top, unbounded = true),
        )
    }
}

private val ERR = Regex("""(^e: |^\s+requires |error:|Error:|ERROR|не найден|not found)""")
private val OK = Regex("""(BUILD SUCCESSFUL|passed|✓|\bOK\b)""")

/** Рассуждение модели как шаг: свёрнутая карточка «Рассуждает», по нажатию — текст и перевод. */
@Composable
fun ReasoningStep(text: String, translate: (suspend (String) -> Result<String>)?) {
    val c = Dsh.colors
    var open by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var translated by remember(text) { mutableStateOf<String?>(null) }
    var showTr by remember(text) { mutableStateOf(false) }
    var busy by remember(text) { mutableStateOf(false) }
    var failed by remember(text) { mutableStateOf(false) }
    ToolCard(
        icon = DshGlyphs.Spark,
        title = stringResource(R.string.chat_thinking),
        sub = if (open) null else text.lineSequence().firstOrNull { it.isNotBlank() }?.trim(),
        onClick = { open = !open },
    ) {
        AnimatedVisibility(open, enter = expandVertically(DshMotion.smooth()) + fadeIn(), exit = shrinkVertically(DshMotion.snappy()) + fadeOut()) {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                Text(if (showTr) translated ?: text else text, style = Dsh.type.callout, color = c.soft)
                if (translate != null) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmallAction(
                        stringResource(
                            when {
                                busy -> R.string.chat_translating
                                failed -> R.string.action_retry
                                showTr -> R.string.chat_view_original
                                else -> R.string.chat_view_translation
                            },
                        ),
                    ) {
                        if (busy) return@SmallAction
                        if (showTr) { showTr = false; return@SmallAction }
                        translated?.let { showTr = true; return@SmallAction }
                        scope.launch {
                            busy = true; failed = false
                            translate(text).fold(onSuccess = { translated = it; showTr = true }, onFailure = { failed = true })
                            busy = false
                        }
                    }
                }
            }
        }
    }
}

/** Маленькая кнопка `.mini`: не ниже 40 dp, радиус 10, low. */
@Composable
internal fun SmallAction(text: String, icon: ImageVector? = null, accent: Boolean = false, onClick: () -> Unit) {
    val c = Dsh.colors
    val ia = remember { MutableInteractionSource() }
    val fg = if (accent) c.accent else c.ink
    Row(
        Modifier.heightIn(min = 40.dp).pressScale(ia, 0.96f).clip(RoundedCornerShape(10.dp)).background(if (accent) c.blueSoft else c.low)
            .clickable(ia, ripple(), role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.size(14.dp))
        Text(text, style = Dsh.type.footnote, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Ответ агента `.msg-ai`: 16 sp, межстрочный 1,6, опциональные сноски `[1]`. */
@Composable
fun AiAnswer(
    text: String,
    modifier: Modifier = Modifier,
    citations: List<com.dsh.core.model.CitationSource> = emptyList(),
    onCitationClick: ((com.dsh.core.model.CitationSource) -> Unit)? = null,
    isStreaming: Boolean = false,
) {
    Column(modifier.fillMaxWidth().padding(top = 4.dp)) {
        MarkdownMessageText(
            text = text,
            color = Dsh.colors.ink,
            citations = citations,
            onCitationClick = onCitationClick,
            isStreaming = isStreaming,
        )
    }
}

/** Ошибка выполнения: красная карточка с полным текстом. */
@Composable
fun RunErrorCard(text: String) {
    val c = Dsh.colors
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(c.redSoft).padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(DshGlyphs.Alert, null, tint = c.danger, modifier = Modifier.size(15.dp))
            Text(stringResource(R.string.chat_run_failed), style = Dsh.type.footnote.copy(fontWeight = FontWeight.SemiBold), color = c.danger)
        }
        Text(text, style = Dsh.type.callout, color = c.ink, modifier = Modifier.padding(top = 4.dp))
    }
}

/** Действия под ответом `.actions`: копировать, повторить, поделиться (+ оценка, если включена). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnswerActions(onCopy: () -> Unit, onRetry: () -> Unit, onShare: () -> Unit, extra: @Composable () -> Unit = {}) {
    val c = Dsh.colors
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        ChatIconBtn(DshGlyphs.Copy, stringResource(R.string.ck_copy), tint = c.muted, iconSize = 18.dp, onClick = onCopy)
        ChatIconBtn(DshGlyphs.Redo, stringResource(R.string.ck_retry), tint = c.muted, iconSize = 18.dp, onClick = onRetry)
        ChatIconBtn(DshGlyphs.Share, stringResource(R.string.ck_share), tint = c.muted, iconSize = 18.dp, onClick = onShare)
        extra()
    }
}

/** Иконка инструмента по имени. */
internal fun toolGlyph(name: String): ImageVector {
    val n = name.lowercase()
    return when {
        n.contains("bash") || n.contains("shell") || n.contains("exec") || n.contains("command") -> DshGlyphs.Term
        n.contains("edit") || n.contains("write") || n.contains("patch") || n.contains("replace") -> DshGlyphs.Pencil
        n.contains("read") || n.contains("view") || n.contains("cat") -> DshGlyphs.File
        n.contains("grep") || n.contains("search") || n.contains("find") || n.contains("glob") || n.contains("list") -> DshGlyphs.Search
        n.contains("web") || n.contains("fetch") || n.contains("http") -> DshGlyphs.Globe
        n.contains("ask") || n.contains("question") -> DshGlyphs.Msg
        n.contains("todo") || n.contains("plan") -> DshGlyphs.Tasks
        else -> DshGlyphs.Bolt
    }
}

/** Разбор сообщения инструмента из типизированных блоков ([com.dsh.core.model.MessageBlock]). */
internal data class ToolMsg(val callId: String, val name: String, val status: String, val body: String, val args: String)

internal fun parseTool(m: ChatMessage): ToolMsg? {
    if (m.role != MessageRole.TOOL) return null
    val blocks = com.dsh.core.model.MessageBlocksCodec.let { m.blocks.ifEmpty { it.decode(m.content, m.role) } }
    for (block in blocks) {
        when (block) {
            is com.dsh.core.model.MessageBlock.ToolCall ->
                return ToolMsg(
                    callId = block.callId,
                    name = block.name,
                    status = block.status,
                    body = block.arguments,
                    args = block.arguments,
                )
            is com.dsh.core.model.MessageBlock.ToolResult ->
                return ToolMsg(
                    callId = block.callId,
                    name = block.name,
                    status = block.status.ifBlank { if (block.isError) "error" else "ok" },
                    body = block.output,
                    args = block.arguments,
                )
            else -> Unit
        }
    }
    return null
}


/** Название шага в карточке — что делает агент (3-е лицо, как в прототипе). */
@Composable
internal fun ckToolTitle(name: String): String {
    val n = name.lowercase()
    return stringResource(
        when {
            n.contains("bash") || n.contains("shell") || n.contains("exec") || n.contains("command") -> R.string.ck_t_cmd
            n.contains("ask_user_question") -> R.string.ck_t_ask
            n.contains("goal") -> R.string.ck_t_goal
            n.contains("subagent") -> R.string.ck_t_sub
            n.contains("todo") -> R.string.ck_t_todo
            n.contains("write") -> R.string.ck_t_write
            n.contains("edit") || n.contains("patch") || n.contains("replace") -> R.string.ck_t_edit
            n.contains("read") || n.contains("view") -> R.string.ck_t_read
            n.contains("web") || n.contains("fetch") -> R.string.ck_t_web
            n.contains("grep") || n.contains("glob") || n.contains("search") || n.contains("find") || n.contains("list") -> R.string.ck_t_search
            else -> R.string.ck_t_generic
        },
    )
}

/** Подпись шапки хода работы — что агент делает сейчас (1-е лицо). */
@Composable
internal fun ckHeadLabel(runningTool: String?): String {
    val n = runningTool?.lowercase() ?: return stringResource(R.string.ck_h_thinking)
    return stringResource(
        when {
            n.contains("bash") || n.contains("shell") || n.contains("exec") || n.contains("command") -> R.string.ck_h_cmd
            n.contains("ask_user_question") -> R.string.ck_h_ask
            n.contains("edit") || n.contains("write") || n.contains("patch") -> R.string.ck_h_edit
            n.contains("read") || n.contains("view") -> R.string.ck_h_read
            n.contains("web") || n.contains("fetch") -> R.string.ck_h_web
            n.contains("grep") || n.contains("glob") || n.contains("search") || n.contains("find") || n.contains("list") -> R.string.ck_h_search
            else -> R.string.ck_h_generic
        },
    )
}

/** «0,4 с», «41 с», «1 мин 4 с». */
@Composable
internal fun ckDuration(ms: Long): String {
    val s = ms / 1000.0
    if (s >= 60) return stringResource(R.string.ck_min_sec, (ms / 60000).toInt(), ((ms / 1000) % 60).toInt())
    val f = java.text.DecimalFormat(if (s < 10) "0.#" else "0", java.text.DecimalFormatSymbols.getInstance())
    return stringResource(R.string.ck_sec, f.format(s))
}
