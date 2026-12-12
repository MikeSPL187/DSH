package com.dsh.feature.chat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.LocalScreenLocked
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.DshFilterChip
import com.dsh.core.designsystem.kit.IconBtn
import com.dsh.core.designsystem.kit.KBtn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class MarkupTool { PEN, ARROW, RECT }

internal data class MarkupNormPoint(val x: Float, val y: Float)

internal data class MarkupStroke(
    val tool: MarkupTool,
    val colorArgb: Long,
    val widthRatio: Float,
    val points: List<MarkupNormPoint>,
)

internal data class FitRect(val left: Float, val top: Float, val width: Float, val height: Float)

internal fun computeFitRect(canvasW: Float, canvasH: Float, bmpW: Int, bmpH: Int): FitRect {
    if (canvasW <= 0f || canvasH <= 0f || bmpW <= 0 || bmpH <= 0) return FitRect(0f, 0f, 0f, 0f)
    val scale = min(canvasW / bmpW.toFloat(), canvasH / bmpH.toFloat())
    val w = bmpW * scale
    val h = bmpH * scale
    return FitRect((canvasW - w) / 2f, (canvasH - h) / 2f, w, h)
}

internal fun mapScreenToNormalized(x: Float, y: Float, rect: FitRect): MarkupNormPoint {
    if (rect.width <= 0f || rect.height <= 0f) return MarkupNormPoint(0.5f, 0.5f)
    return MarkupNormPoint(
        x = ((x - rect.left) / rect.width).coerceIn(0f, 1f),
        y = ((y - rect.top) / rect.height).coerceIn(0f, 1f),
    )
}

private val MARKUP_COLORS = listOf(
    0xFFE11D48L, // Red
    0xFFF59E0BL, // Amber
    0xFF10B981L, // Emerald
    0xFF2563EBL, // Blue
    0xFFFFFFFFL, // White
    0xFF111827L, // Ink
)

private val MARKUP_WIDTH_RATIOS = listOf(0.005f, 0.011f, 0.020f)
private const val MAX_MARKUP_EDGE_PX = 2048
private const val MAX_EXPORT_BYTES = 8 * 1024 * 1024

/**
 * Полноэкранный редактор разметки фото/скриншотов на Compose Canvas (маркер, стрелка, рамка,
 * 6 цветов, 3 толщины, Undo, загрузка и PNG-экспорт <= 8 MiB строго на Dispatchers.IO).
 */
@Composable
fun ImageMarkupSheet(
    sourcePath: String? = null,
    sourceBytes: ByteArray? = null,
    onExport: (ByteArray) -> Unit,
    onDismiss: () -> Unit,
) {
    if (LocalScreenLocked.current || ScreenLockState.locked) return
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var decodedBitmap by remember(sourcePath, sourceBytes) { mutableStateOf<Bitmap?>(null) }
    var imageBitmap by remember(sourcePath, sourceBytes) { mutableStateOf<ImageBitmap?>(null) }
    var exporting by remember { mutableStateOf(false) }

    LaunchedEffect(sourcePath, sourceBytes) {
        val loaded = withContext(Dispatchers.IO) {
            decodeBoundedMarkupBitmap(sourcePath, sourceBytes, MAX_MARKUP_EDGE_PX)
        }
        decodedBitmap = loaded
        imageBitmap = loaded?.asImageBitmap()
    }
    DisposableEffect(decodedBitmap) {
        val ref = decodedBitmap
        onDispose { ref?.recycle() }
    }

    var selectedTool by remember { mutableStateOf(MarkupTool.PEN) }
    var selectedColorIdx by remember { mutableIntStateOf(0) }
    var selectedWidthIdx by remember { mutableIntStateOf(1) }
    val strokes = remember { mutableStateListOf<MarkupStroke>() }
    var activeStroke by remember { mutableStateOf<MarkupStroke?>(null) }
    var fitRect by remember { mutableStateOf(FitRect(0f, 0f, 0f, 0f)) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(c.bg)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconBtn(DshGlyphs.X, stringResource(R.string.w6_markup_cancel), onClick = onDismiss)
                Text(
                    text = stringResource(R.string.w6_markup_title),
                    style = ckDisplay(17.sp, 22.sp),
                    color = c.t1,
                    modifier = Modifier.weight(1f),
                )
                IconBtn(
                    icon = DshGlyphs.Undo,
                    description = stringResource(R.string.w6_markup_undo),
                    tint = if (strokes.isNotEmpty()) c.t1 else c.t3,
                    onClick = { if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex) },
                )
                KBtn(
                    text = stringResource(if (exporting) R.string.w6_markup_exporting else R.string.w6_markup_done),
                    onClick = {
                        val bmp = decodedBitmap ?: return@KBtn
                        if (exporting || bmp.isRecycled) return@KBtn
                        val workCopy = runCatching { bmp.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull() ?: return@KBtn
                        exporting = true
                        val snapshot = strokes.toList()
                        scope.launch {
                            val bytes = withContext(Dispatchers.IO) {
                                try {
                                    exportAnnotatedBitmapCopyBytes(workCopy, snapshot, MAX_EXPORT_BYTES)
                                } finally {
                                    workCopy.recycle()
                                }
                            }
                            exporting = false
                            if (bytes != null) onExport(bytes)
                        }
                    },
                    kind = BtnKind.Primary,
                    height = 40.dp,
                    radius = 12.dp,
                    fontSize = 14.sp,
                    enabled = imageBitmap != null && !exporting,
                    busy = exporting,
                    horizontal = 14.dp,
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(c.s1),
                contentAlignment = Alignment.Center,
            ) {
                val img = imageBitmap
                if (img == null) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        DshSpinner(c.accent, size = 24.dp)
                        Text(stringResource(R.string.w6_markup_loading), style = ckBody(13.5.sp), color = c.t3)
                    }
                } else {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(selectedTool, selectedColorIdx, selectedWidthIdx, img) {
                                detectDragGestures(
                                    onDragStart = { offset ->
                                        val rect = computeFitRect(size.width.toFloat(), size.height.toFloat(), img.width, img.height)
                                        fitRect = rect
                                        val p = mapScreenToNormalized(offset.x, offset.y, rect)
                                        activeStroke = MarkupStroke(
                                            tool = selectedTool,
                                            colorArgb = MARKUP_COLORS[selectedColorIdx],
                                            widthRatio = MARKUP_WIDTH_RATIOS[selectedWidthIdx],
                                            points = listOf(p, p),
                                        )
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        val cur = activeStroke ?: return@detectDragGestures
                                        val p = mapScreenToNormalized(change.position.x, change.position.y, fitRect)
                                        activeStroke = if (cur.tool == MarkupTool.PEN) {
                                            cur.copy(points = cur.points + p)
                                        } else {
                                            cur.copy(points = listOf(cur.points.first(), p))
                                        }
                                    },
                                    onDragEnd = {
                                        activeStroke?.let { strokes += it }
                                        activeStroke = null
                                    },
                                    onDragCancel = { activeStroke = null },
                                )
                            },
                    ) {
                        val rect = computeFitRect(size.width, size.height, img.width, img.height)
                        drawImage(
                            image = img,
                            dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                            dstSize = IntSize(rect.width.roundToInt().coerceAtLeast(1), rect.height.roundToInt().coerceAtLeast(1)),
                        )
                        strokes.forEach { drawComposeStroke(it, rect) }
                        activeStroke?.let { drawComposeStroke(it, rect) }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.s1)
                    .border(1.dp, c.line)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DshFilterChip(
                        label = stringResource(R.string.w6_markup_tool_pen),
                        selected = selectedTool == MarkupTool.PEN,
                        onClick = { selectedTool = MarkupTool.PEN },
                        icon = DshGlyphs.Pencil,
                        modifier = Modifier.weight(1f),
                    )
                    DshFilterChip(
                        label = stringResource(R.string.w6_markup_tool_arrow),
                        selected = selectedTool == MarkupTool.ARROW,
                        onClick = { selectedTool = MarkupTool.ARROW },
                        icon = DshGlyphs.Arrow,
                        modifier = Modifier.weight(1f),
                    )
                    DshFilterChip(
                        label = stringResource(R.string.w6_markup_tool_rect),
                        selected = selectedTool == MarkupTool.RECT,
                        onClick = { selectedTool = MarkupTool.RECT },
                        icon = DshGlyphs.Box,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        MARKUP_COLORS.forEachIndexed { idx, argb ->
                            val selected = idx == selectedColorIdx
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.RadioButton) { selectedColorIdx = idx }
                                    .semantics { contentDescription = "Color ${idx + 1}" },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(Color(argb))
                                        .border(if (selected) 2.5.dp else 1.dp, if (selected) c.accent else c.line, CircleShape),
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(6.dp, 11.dp, 16.dp).forEachIndexed { idx, dotSize ->
                            val selected = idx == selectedWidthIdx
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) c.accentSoft else c.s2)
                                    .clickable(role = Role.RadioButton) { selectedWidthIdx = idx }
                                    .semantics { contentDescription = "Width ${idx + 1}" },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier
                                        .size(dotSize)
                                        .clip(CircleShape)
                                        .background(if (selected) c.accent else c.t2),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawComposeStroke(stroke: MarkupStroke, rect: FitRect) {
    if (stroke.points.isEmpty() || rect.width <= 0f || rect.height <= 0f) return
    val color = Color(stroke.colorArgb)
    val strokePx = (stroke.widthRatio * min(rect.width, rect.height)).coerceIn(3f, 36f)
    fun pt(p: MarkupNormPoint) = Offset(rect.left + p.x * rect.width, rect.top + p.y * rect.height)
    when (stroke.tool) {
        MarkupTool.PEN -> {
            val path = Path().apply {
                val p0 = pt(stroke.points.first())
                moveTo(p0.x, p0.y)
                for (i in 1 until stroke.points.size) {
                    val p = pt(stroke.points[i])
                    lineTo(p.x, p.y)
                }
            }
            drawPath(path, color = color, style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        MarkupTool.ARROW -> {
            val p0 = pt(stroke.points.first())
            val p1 = pt(stroke.points.last())
            drawLine(color = color, start = p0, end = p1, strokeWidth = strokePx, cap = StrokeCap.Round)
            val angle = atan2(p1.y - p0.y, p1.x - p0.x)
            val headLen = (strokePx * 3.5f).coerceAtLeast(18f)
            val spread = 0.5f
            val wing1 = Offset(p1.x - headLen * cos(angle - spread), p1.y - headLen * sin(angle - spread))
            val wing2 = Offset(p1.x - headLen * cos(angle + spread), p1.y - headLen * sin(angle + spread))
            drawLine(color = color, start = p1, end = wing1, strokeWidth = strokePx, cap = StrokeCap.Round)
            drawLine(color = color, start = p1, end = wing2, strokeWidth = strokePx, cap = StrokeCap.Round)
        }
        MarkupTool.RECT -> {
            val p0 = pt(stroke.points.first())
            val p1 = pt(stroke.points.last())
            val r = Rect(min(p0.x, p1.x), min(p0.y, p1.y), max(p0.x, p1.x), max(p0.y, p1.y))
            drawRect(color = color, topLeft = r.topLeft, size = Size(r.width, r.height), style = Stroke(width = strokePx, join = StrokeJoin.Round))
        }
    }
}

private fun decodeBoundedMarkupBitmap(path: String?, bytes: ByteArray?, maxEdge: Int): Bitmap? = runCatching {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    when {
        bytes != null -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        !path.isNullOrBlank() -> BitmapFactory.decodeFile(path, opts)
        else -> return@runCatching null
    }
    if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
    val sample = calculateInSampleSize(opts.outWidth, opts.outHeight, maxEdge, maxEdge)
    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
    val raw = when {
        bytes != null -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        !path.isNullOrBlank() -> BitmapFactory.decodeFile(path, decodeOpts)
        else -> null
    } ?: return@runCatching null
    val longest = max(raw.width, raw.height)
    if (longest <= maxEdge) return@runCatching raw
    val ratio = maxEdge.toFloat() / longest.toFloat()
    val scaled = Bitmap.createScaledBitmap(raw, (raw.width * ratio).roundToInt().coerceAtLeast(1), (raw.height * ratio).roundToInt().coerceAtLeast(1), true)
    if (scaled !== raw) raw.recycle()
    scaled
}.getOrNull()

internal fun exportAnnotatedImageBytes(
    source: Bitmap,
    strokes: List<MarkupStroke>,
    maxBytes: Int = MAX_EXPORT_BYTES,
): ByteArray? = runCatching {
    val out = source.copy(Bitmap.Config.ARGB_8888, true) ?: return@runCatching null
    try {
        exportAnnotatedBitmapCopyBytes(out, strokes, maxBytes)
    } finally {
        out.recycle()
    }
}.getOrNull()

internal fun exportAnnotatedBitmapCopyBytes(
    out: Bitmap,
    strokes: List<MarkupStroke>,
    maxBytes: Int = MAX_EXPORT_BYTES,
): ByteArray? = runCatching {
        val canvas = android.graphics.Canvas(out)
        val w = out.width.toFloat()
        val h = out.height.toFloat()
        val minDim = min(w, h)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        for (s in strokes) {
            if (s.points.isEmpty()) continue
            paint.color = s.colorArgb.toInt()
            val strokePx = (s.widthRatio * minDim).coerceIn(3f, 48f)
            paint.strokeWidth = strokePx
            when (s.tool) {
                MarkupTool.PEN -> {
                    val p = AndroidPath().apply {
                        moveTo(s.points.first().x * w, s.points.first().y * h)
                        for (i in 1 until s.points.size) lineTo(s.points[i].x * w, s.points[i].y * h)
                    }
                    canvas.drawPath(p, paint)
                }
                MarkupTool.ARROW -> {
                    val x0 = s.points.first().x * w; val y0 = s.points.first().y * h
                    val x1 = s.points.last().x * w; val y1 = s.points.last().y * h
                    canvas.drawLine(x0, y0, x1, y1, paint)
                    val angle = atan2(y1 - y0, x1 - x0)
                    val headLen = (strokePx * 3.5f).coerceAtLeast(18f)
                    canvas.drawLine(x1, y1, x1 - headLen * cos(angle - 0.5f), y1 - headLen * sin(angle - 0.5f), paint)
                    canvas.drawLine(x1, y1, x1 - headLen * cos(angle + 0.5f), y1 - headLen * sin(angle + 0.5f), paint)
                }
                MarkupTool.RECT -> {
                    val x0 = s.points.first().x * w; val y0 = s.points.first().y * h
                    val x1 = s.points.last().x * w; val y1 = s.points.last().y * h
                    canvas.drawRect(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1), paint)
                }
            }
        }
        val stream = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.PNG, 100, stream)
        var bytes = stream.toByteArray()
        if (bytes.size > maxBytes) {
            stream.reset()
            out.compress(Bitmap.CompressFormat.JPEG, 92, stream)
            bytes = stream.toByteArray()
        }
        if (bytes.size > maxBytes) {
            stream.reset()
            out.compress(Bitmap.CompressFormat.JPEG, 80, stream)
            bytes = stream.toByteArray()
        }
        bytes
    }.getOrNull()
