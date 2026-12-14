package com.dsh.feature.chat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import java.io.ByteArrayOutputStream
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

internal const val MAX_MARKUP_EDGE_PX = 2048
internal const val MAX_EXPORT_BYTES = 8 * 1024 * 1024

internal fun decodeBoundedMarkupBitmap(path: String?, bytes: ByteArray?, maxEdge: Int): Bitmap? = runCatching {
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
    val scaled = Bitmap.createScaledBitmap(
        raw,
        (raw.width * ratio).roundToInt().coerceAtLeast(1),
        (raw.height * ratio).roundToInt().coerceAtLeast(1),
        true,
    )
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
                val x0 = s.points.first().x * w
                val y0 = s.points.first().y * h
                val x1 = s.points.last().x * w
                val y1 = s.points.last().y * h
                canvas.drawLine(x0, y0, x1, y1, paint)
                val angle = atan2(y1 - y0, x1 - x0)
                val headLen = (strokePx * 3.5f).coerceAtLeast(18f)
                canvas.drawLine(x1, y1, x1 - headLen * cos(angle - 0.5f), y1 - headLen * sin(angle - 0.5f), paint)
                canvas.drawLine(x1, y1, x1 - headLen * cos(angle + 0.5f), y1 - headLen * sin(angle + 0.5f), paint)
            }
            MarkupTool.RECT -> {
                val x0 = s.points.first().x * w
                val y0 = s.points.first().y * h
                val x1 = s.points.last().x * w
                val y1 = s.points.last().y * h
                canvas.drawRect(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1), paint)
            }
        }
    }
    val stream = ByteArrayOutputStream()
    out.compress(Bitmap.CompressFormat.PNG, 100, stream)
    var bytes = stream.toByteArray()
    // Keep PNG format by downscaling before falling back to JPEG so `.png` exports stay valid PNGs.
    if (bytes.size > maxBytes) {
        for (scale in listOf(0.75f, 0.55f, 0.40f)) {
            val sw = (out.width * scale).roundToInt().coerceAtLeast(1)
            val sh = (out.height * scale).roundToInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(out, sw, sh, true)
            try {
                stream.reset()
                scaled.compress(Bitmap.CompressFormat.PNG, 100, stream)
                bytes = stream.toByteArray()
            } finally {
                if (scaled !== out) scaled.recycle()
            }
            if (bytes.size <= maxBytes) return@runCatching bytes
        }
    }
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
