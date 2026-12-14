package com.dsh.feature.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import kotlinx.coroutines.launch

/**
 * Вложения над строкой ввода `.atts`: плитка 54 dp — миниатюра фото или значок файла,
 * имя и тип; круглая «×» убирает.
 */
@Composable
internal fun AttachmentRail(attachments: List<ChatAttachment>, onRemove: (ChatAttachment) -> Unit, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        attachments.forEach { a ->
            Box {
                Row(
                    Modifier.height(54.dp).widthIn(max = 200.dp).clip(RoundedCornerShape(14.dp)).background(c.s2).padding(start = 6.dp, end = 28.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val thumb = rememberThumb(
                        path = a.localPath.takeIf { a.isImageAttachment() },
                        bytes = a.inMemoryBytes.takeIf { a.isImageAttachment() },
                    )
                    if (thumb != null) {
                        androidx.compose.foundation.Image(
                            thumb, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, c.line, RoundedCornerShape(10.dp)),
                        )
                    } else Box(Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(c.s1), contentAlignment = Alignment.Center) {
                        Icon(if (a.isImageAttachment()) DshGlyphs.Image else DshGlyphs.File, null, tint = c.accent, modifier = Modifier.size(18.dp))
                    }
                    Column {
                        Text(a.displayName, style = ckBody(13.sp, 16.sp, FontWeight.Medium), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 120.dp))
                        Text(
                            if (a.isImageAttachment()) stringResource(R.string.ck_att_image) else listOf(stringResource(R.string.ck_att_file), a.formattedSize()).filter { it.isNotBlank() }.joinToString(" · "),
                            style = ckBody(12.5.sp, 16.sp), color = c.t2, maxLines = 1,
                        )
                    }
                }
                val desc = stringResource(R.string.ck_att_remove)
                Box(
                    Modifier.align(Alignment.TopEnd).size(40.dp).graphicsLayer { translationX = 10.dp.toPx(); translationY = -6.dp.toPx() }
                        .clip(CircleShape).clickable(role = Role.Button) { onRemove(a) }.semantics { contentDescription = desc },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(20.dp).clip(CircleShape).background(c.t3), contentAlignment = Alignment.Center) {
                        Icon(DshGlyphs.X, null, tint = c.bg, modifier = Modifier.size(12.dp))
                    }
                }
            }
        }
    }
}

/** Миниатюра фото ~126 px по меньшей стороне, читается в фоне (с диска или из RAM-буфера Инкогнито). */
@Composable
private fun rememberThumb(path: String?, bytes: ByteArray? = null): androidx.compose.ui.graphics.ImageBitmap? {
    var bmp by remember(path, bytes) { androidx.compose.runtime.mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(path, bytes) {
        if (path == null && bytes == null) return@LaunchedEffect
        bmp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                if (path != null) android.graphics.BitmapFactory.decodeFile(path, o)
                else android.graphics.BitmapFactory.decodeByteArray(bytes!!, 0, bytes.size, o)
                var s = 1
                while (minOf(o.outWidth, o.outHeight) / (s * 2) >= 126) s *= 2
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = s }
                val decoded = if (path != null) android.graphics.BitmapFactory.decodeFile(path, opts)
                else android.graphics.BitmapFactory.decodeByteArray(bytes!!, 0, bytes.size, opts)
                decoded?.asImageBitmap()
            }.getOrNull()
        }
    }
    return bmp
}

/** Плашка режима плана над полем ввода: агент сначала покажет шаги и подождёт «да». */
@Composable
internal fun PlanModeBar(onExit: () -> Unit) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier.padding(bottom = 8.dp).fillMaxWidth().clip(shape).background(c.accentSoft.compositeOn(c.bg))
            .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(DshGlyphs.Tasks, null, tint = c.accent, modifier = Modifier.size(18.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.plan_banner_title), style = ckBody(14.sp, 18.sp, FontWeight.Medium), color = c.accent)
            Text(
                stringResource(R.string.plan_banner_desc),
                style = ckBody(12.5.sp, 16.sp),
                color = c.t2,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ChatIconBtn(DshGlyphs.X, stringResource(R.string.plan_banner_exit), tint = c.t2, iconSize = 18.dp, onClick = onExit)
    }
}

/** Действие с целью сессии из [PlanDock]. */
enum class GoalAction { PAUSE, RESUME, EDIT, COMPLETE, CLEAR }

/** Цель и план сессии (goal / todos Host). */
@Composable
internal fun PlanDock(
    goal: com.dsh.core.model.GoalInfo?,
    todos: List<com.dsh.core.model.TodoEntryInfo>,
    onGoal: suspend (GoalAction, String?) -> Result<Unit> = { _, _ -> Result.success(Unit) },
) {
    val c = Dsh.colors
    var open by remember { androidx.compose.runtime.mutableStateOf(false) }
    var editing by remember { androidx.compose.runtime.mutableStateOf(false) }
    var draft by remember { androidx.compose.runtime.mutableStateOf("") }
    var sure by remember { androidx.compose.runtime.mutableStateOf(false) }
    var busy by remember { androidx.compose.runtime.mutableStateOf(false) }
    var failed by remember { androidx.compose.runtime.mutableStateOf(false) }
    var lastGoal by remember { androidx.compose.runtime.mutableStateOf(goal) }
    if (goal != null) lastGoal = goal
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(sure) { if (sure) { kotlinx.coroutines.delay(3000); sure = false } }
    LaunchedEffect(goal?.id) {
        if (goal == null) {
            editing = false
            sure = false
        }
    }
    fun run(action: GoalAction, text: String? = null) {
        if (busy) return
        busy = true; failed = false
        scope.launch {
            val ok = onGoal(action, text).isSuccess
            busy = false; failed = !ok
            if (ok && action == GoalAction.EDIT) editing = false
        }
    }
    val done = todos.count { it.status == "completed" }
    val current = todos.firstOrNull { it.status == "in_progress" } ?: todos.firstOrNull { it.status != "completed" }
    val shape = RoundedCornerShape(18.dp)
    val canAct = goal != null && goal.id.isNotEmpty() && goal.phase != "complete"
    Column(
        Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp).fillMaxWidth().floatShadow(shape, c.isDark).clip(shape)
            .background(c.glass.compositeOn(c.bg)).border(1.dp, c.glassLine, shape)
            .padding(horizontal = 14.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable(role = Role.Button) { open = !open; editing = false },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(if (goal != null) DshGlyphs.Flow else DshGlyphs.Tasks, null, tint = c.accent, modifier = Modifier.size(16.dp))
            Text(
                goal?.objective ?: (current?.content ?: stringResource(R.string.ck_plan_done)),
                style = ckBody(14.sp, 18.sp, FontWeight.Medium), color = c.t1,
                maxLines = if (open) 6 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            if (todos.isNotEmpty()) Text(stringResource(R.string.ck_plan_progress, done, todos.size), style = ckBody(12.5.sp, 16.sp), color = c.t3)
            Icon(DshGlyphs.Chev, null, tint = c.t3, modifier = Modifier.size(16.dp).graphicsLayer { rotationZ = if (open) 180f else 0f })
        }
        if (goal != null) {
            val paused = goal.phase == "paused"
            val blocked = goal.phase == "blocked"
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (paused || blocked) c.warn else c.ok))
                Text(
                    when {
                        paused -> stringResource(R.string.goal_state_paused)
                        blocked -> stringResource(R.string.goal_state_blocked)
                        goal.maxGoalRounds > 0 -> stringResource(R.string.goal_state_rounds, goal.roundsStarted.coerceAtLeast(1), goal.maxGoalRounds)
                        else -> stringResource(R.string.goal_state_active)
                    },
                    style = ckBody(12.5.sp, 16.sp), color = c.t3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val progress = when {
            todos.isNotEmpty() -> done / todos.size.toFloat()
            goal != null && goal.maxGoalRounds > 0 -> (goal.roundsStarted / goal.maxGoalRounds.toFloat()).coerceIn(0f, 1f)
            else -> null
        }
        if (progress != null) Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(c.s3)) {
            Box(Modifier.fillMaxWidth(progress).height(4.dp).clip(RoundedCornerShape(2.dp)).background(c.accent))
        }
        goal?.blockedReason?.takeIf { it.isNotBlank() }?.let { Text(it, style = ckBody(12.5.sp, 16.sp), color = c.warn, modifier = Modifier.padding(top = 6.dp)) }
        if (failed) Text(stringResource(R.string.goal_failed), style = ckBody(12.5.sp, 16.sp), color = c.danger, modifier = Modifier.padding(top = 6.dp))
        AnimatedVisibility(open && canAct && !editing, enter = expandVertically(DshMotion.snappy()) + fadeIn(), exit = shrinkVertically(DshMotion.snappy()) + fadeOut()) {
            val g = goal ?: lastGoal ?: return@AnimatedVisibility
            val actEnabled = !busy && goal != null
            Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val resume = g.phase != "active"
                    GoalButton(if (resume) DshGlyphs.Play else DshGlyphs.Pause, stringResource(if (resume) R.string.goal_resume else R.string.goal_pause), Modifier.weight(1f), enabled = actEnabled) {
                        run(if (resume) GoalAction.RESUME else GoalAction.PAUSE)
                    }
                    GoalButton(DshGlyphs.Pencil, stringResource(R.string.goal_edit), Modifier.weight(1f), enabled = actEnabled) { draft = g.objective; editing = true }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GoalButton(DshGlyphs.Check, stringResource(R.string.goal_done), Modifier.weight(1f), enabled = actEnabled) { run(GoalAction.COMPLETE) }
                    GoalButton(DshGlyphs.X, stringResource(if (sure) R.string.goal_clear_sure else R.string.goal_clear), Modifier.weight(1f), danger = sure, enabled = actEnabled) {
                        if (sure) { sure = false; run(GoalAction.CLEAR) } else sure = true
                    }
                }
            }
        }
        AnimatedVisibility(open && editing, enter = expandVertically(DshMotion.snappy()) + fadeIn(), exit = shrinkVertically(DshMotion.snappy()) + fadeOut()) {
            Column(Modifier.padding(top = 10.dp, bottom = 4.dp)) {
                val fieldDesc = stringResource(R.string.goal_field)
                BasicTextField(
                    value = draft, onValueChange = { draft = it },
                    textStyle = ckBody(14.sp, 19.sp).copy(color = c.t1), cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).clip(RoundedCornerShape(12.dp)).background(c.s1)
                        .border(1.dp, c.accent, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp)
                        .semantics { contentDescription = fieldDesc },
                )
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
                    GoalButton(null, stringResource(R.string.action_cancel), enabled = !busy) { editing = false }
                    GoalButton(null, stringResource(R.string.goal_save), accent = true, enabled = !busy && goal != null && draft.isNotBlank()) { run(GoalAction.EDIT, draft.trim()) }
                }
            }
        }
        AnimatedVisibility(open && todos.isNotEmpty(), enter = expandVertically(DshMotion.snappy()) + fadeIn(), exit = shrinkVertically(DshMotion.snappy()) + fadeOut()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(top = 8.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                todos.forEach { t ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val st = when (t.status) { "completed" -> c.ok; "in_progress" -> c.accent; else -> c.t3 }
                        Box(Modifier.size(16.dp).clip(CircleShape).background(if (t.status == "completed") st else Color.Transparent).border(1.5.dp, st, CircleShape), contentAlignment = Alignment.Center) {
                            if (t.status == "completed") Icon(DshGlyphs.Check, null, tint = c.onAccent, modifier = Modifier.size(11.dp))
                            if (t.status == "in_progress") Box(Modifier.size(6.dp).clip(CircleShape).background(st))
                        }
                        Text(t.content, style = ckBody(13.5.sp, 18.sp), color = if (t.status == "completed") c.t3 else c.t1, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun GoalButton(
    icon: ImageVector?,
    label: String,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = Dsh.colors
    val bg = when {
        accent -> c.accent
        danger -> c.danger.copy(alpha = 0.14f)
        else -> c.s2
    }
    val fg = when {
        accent -> c.onAccent
        danger -> c.danger
        else -> c.t1
    }
    Row(
        modifier.height(40.dp).clip(RoundedCornerShape(12.dp)).background(bg).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp).graphicsLayer { alpha = if (enabled) 1f else 0.5f },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.size(14.dp))
        Text(label, style = ckBody(13.5.sp, 18.sp), color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Над строкой ввода: в черновике секрет — агент и журнал сессии получат его целиком; «Убрать» вырезает его. */
@Composable
internal fun SecretWarning(shown: String, onRemove: () -> Unit) {
    val c = Dsh.colors
    Row(
        Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.warnSoft)
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(DshGlyphs.Key, null, tint = c.warn, modifier = Modifier.size(16.dp))
        Text(stringResource(R.string.secret_warning, shown), style = ckBody(12.5.sp, 16.sp), color = c.t1, modifier = Modifier.weight(1f))
        Box(
            Modifier.height(40.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onRemove).padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) { Text(stringResource(R.string.secret_remove), style = ckBody(13.5.sp, 18.sp, FontWeight.Medium), color = c.warn) }
    }
}
