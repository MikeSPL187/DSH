package com.dsh.feature.chat

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.protocol.AttachmentImageRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_VISIBLE_IMAGES = 3
private val THUMBNAIL_SIZE_DP = 132.dp

/**
 * Миниатюры картинок в сообщении (скруглённые, как в веб-клиенте).
 *
 * Байты загружаются по требованию через [ChatServices.loadImage] и декодируются с `inSampleSize`
 * под размер плитки (защита от OOM на 12MP+ фото); если изображений больше [MAX_VISIBLE_IMAGES],
 * на последней плитке показывается бейдж `+N`.
 */
@Composable
fun MessageImagesRow(
    images: List<AttachmentImageRef>,
    modifier: Modifier = Modifier,
) {
    if (images.isEmpty()) return
    val visible = images.take(MAX_VISIBLE_IMAGES)
    val overflowCount = hiddenImageCount(images.size)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
    ) {
        visible.forEachIndexed { index, ref ->
            val badgeCount = if (index == visible.lastIndex) overflowCount else 0
            Thumbnail(
                ref = ref,
                overflowCount = badgeCount,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .widthIn(max = THUMBNAIL_SIZE_DP)
                    .aspectRatio(1f),
            )
        }
    }
}

@Composable
private fun Thumbnail(
    ref: AttachmentImageRef,
    overflowCount: Int = 0,
    modifier: Modifier = Modifier,
) {
    var bitmap by remember(ref.attachmentId) { mutableStateOf<ImageBitmap?>(null) }
    var loading by remember(ref.attachmentId) { mutableStateOf(true) }
    val services = LocalChatServices.current
    val density = LocalDensity.current
    val targetPx = remember(density) {
        with(density) { THUMBNAIL_SIZE_DP.roundToPx() }.coerceIn(128, 512)
    }
    LaunchedEffect(ref.attachmentId, targetPx) {
        loading = true
        bitmap = null
        try {
            val bytes = runSuspendCatching { services.loadImage(ref) }.getOrNull()
            bitmap = if (bytes != null) {
                withContext(Dispatchers.Default) {
                    decodeSampledBitmap(bytes, targetPx, targetPx)?.asImageBitmap()
                }
            } else {
                null
            }
        } finally {
            loading = false
        }
    }
    // Фото над пузырём пользователя: скругление 16, как у плиток `.ph`.
    val c = com.dsh.core.designsystem.Dsh.colors
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(c.low, shape)
            .border(1.dp, c.line, shape),
        contentAlignment = Alignment.Center,
    ) {
        val loaded = bitmap
        when {
            loaded != null -> Image(
                bitmap = loaded,
                contentDescription = ref.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            loading -> DshSpinner(color = c.accent, size = 18.dp, stroke = 2.dp)
            else -> Icon(
                imageVector = DshGlyphs.Image,
                contentDescription = ref.name,
                tint = c.muted,
                modifier = Modifier.size(24.dp),
            )
        }
        if (overflowCount > 0) {
            val badgeText = "+$overflowCount"
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.56f))
                    .semantics { contentDescription = badgeText },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = badgeText,
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

internal fun hiddenImageCount(totalImages: Int, maxVisible: Int = MAX_VISIBLE_IMAGES): Int =
    (totalImages - maxVisible.coerceAtLeast(1)).coerceAtLeast(0)

/**
 * Рассчитать наибольшую степень двойки `inSampleSize`, при которой декодированное изображение
 * остаётся не меньше `reqWidth × reqHeight` (или `1`, если исходник уже компактный).
 */
internal fun calculateInSampleSize(
    srcWidth: Int,
    srcHeight: Int,
    reqWidth: Int,
    reqHeight: Int,
): Int {
    if (srcWidth <= 0 || srcHeight <= 0 || reqWidth <= 0 || reqHeight <= 0) return 1
    var sampleSize = 1
    if (srcHeight > reqHeight || srcWidth > reqWidth) {
        val halfHeight = srcHeight / 2
        val halfWidth = srcWidth / 2
        while ((halfHeight / sampleSize) >= reqHeight && (halfWidth / sampleSize) >= reqWidth) {
            sampleSize *= 2
        }
    }
    return sampleSize.coerceAtLeast(1)
}

private fun decodeSampledBitmap(
    bytes: ByteArray,
    reqWidth: Int,
    reqHeight: Int,
): android.graphics.Bitmap? = runCatching {
    if (bytes.isEmpty()) return@runCatching null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, reqWidth, reqHeight)
    }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
}.getOrNull()
