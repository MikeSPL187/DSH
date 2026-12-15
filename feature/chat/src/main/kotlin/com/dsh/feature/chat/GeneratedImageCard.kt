package com.dsh.feature.chat

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.GeneratedImageArtifact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Карточка сгенерированного изображения: асинхронная загрузка ImageBitmap на Dispatchers.IO,
 * подпись промпта/модели и 4 действия >= 40 dp (В галерею, Разметить, Изменить, Повторить).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GeneratedImageCard(
    artifact: GeneratedImageArtifact,
    onSaveToGallery: (GeneratedImageArtifact) -> Unit,
    onMarkup: (GeneratedImageArtifact) -> Unit,
    onEdit: (GeneratedImageArtifact) -> Unit,
    onRegenerate: (GeneratedImageArtifact) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(18.dp)
    var bitmap by remember(artifact.id, artifact.localPath, artifact.inMemoryPngBase64) {
        mutableStateOf<ImageBitmap?>(null)
    }
    var decodeFinished by remember(artifact.id, artifact.localPath, artifact.inMemoryPngBase64) {
        mutableStateOf(false)
    }
    var retryTick by remember(artifact.id, artifact.localPath, artifact.inMemoryPngBase64) {
        mutableIntStateOf(0)
    }
    LaunchedEffect(artifact.id, artifact.localPath, artifact.inMemoryPngBase64, retryTick) {
        decodeFinished = false
        bitmap = withContext(Dispatchers.IO) {
            decodeGeneratedImage(artifact)
        }
        decodeFinished = true
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(shape)
            .background(c.bg)
            .border(1.dp, c.line, shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val img = bitmap
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = artifact.prompt,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp, max = 360.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.low),
            )
        } else if (!decodeFinished) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.low),
                contentAlignment = Alignment.Center,
            ) {
                DshSpinner(c.accent, size = 22.dp)
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.low)
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            ) {
                Icon(DshGlyphs.Alert, contentDescription = null, tint = c.muted, modifier = Modifier.size(22.dp))
                Text(
                    text = stringResource(R.string.w6_gen_img_load_failed),
                    style = ckBody(13.sp, 18.sp),
                    color = c.muted,
                )
                KBtn(
                    text = stringResource(R.string.w6_gen_img_retry),
                    onClick = { retryTick += 1 },
                    kind = BtnKind.Ghost,
                    icon = DshGlyphs.Redo,
                    height = 40.dp,
                    radius = 12.dp,
                    fontSize = 13.sp,
                    horizontal = 12.dp,
                )
            }
        }

        if (artifact.prompt.isNotBlank() || artifact.model.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = artifact.prompt,
                    style = ckBody(13.sp, 18.sp),
                    color = c.soft,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (artifact.model.isNotBlank()) {
                    Text(
                        text = artifact.model,
                        style = ckBody(11.5.sp, 15.sp, FontWeight.Medium),
                        color = c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 140.dp),
                    )
                }
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            KBtn(
                text = stringResource(R.string.w6_gen_img_gallery),
                onClick = { onSaveToGallery(artifact) },
                kind = BtnKind.Ghost,
                icon = DshGlyphs.Down,
                height = 40.dp,
                radius = 12.dp,
                fontSize = 13.sp,
                horizontal = 12.dp,
            )
            KBtn(
                text = stringResource(R.string.w6_gen_img_markup),
                onClick = { onMarkup(artifact) },
                kind = BtnKind.Ghost,
                icon = DshGlyphs.Pencil,
                height = 40.dp,
                radius = 12.dp,
                fontSize = 13.sp,
                horizontal = 12.dp,
            )
            KBtn(
                text = stringResource(R.string.w6_gen_img_edit),
                onClick = { onEdit(artifact) },
                kind = BtnKind.Ghost,
                icon = DshGlyphs.Image,
                height = 40.dp,
                radius = 12.dp,
                fontSize = 13.sp,
                horizontal = 12.dp,
            )
            KBtn(
                text = stringResource(R.string.w6_gen_img_retry),
                onClick = { onRegenerate(artifact) },
                kind = BtnKind.Ghost,
                icon = DshGlyphs.Redo,
                height = 40.dp,
                radius = 12.dp,
                fontSize = 13.sp,
                horizontal = 12.dp,
            )
        }
    }
}

private fun decodeGeneratedImage(artifact: GeneratedImageArtifact): ImageBitmap? = runCatching {
    val maxEdge = 1536
    val b64 = artifact.inMemoryPngBase64
    if (!b64.isNullOrBlank()) {
        val raw = Base64.decode(b64, Base64.DEFAULT)
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
        val sample = calculateInSampleSize(opts.outWidth, opts.outHeight, maxEdge, maxEdge)
        BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    } else if (!artifact.localPath.isNullOrBlank()) {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(artifact.localPath, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
        val sample = calculateInSampleSize(opts.outWidth, opts.outHeight, maxEdge, maxEdge)
        BitmapFactory.decodeFile(artifact.localPath, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    } else {
        null
    }
}.getOrNull()
