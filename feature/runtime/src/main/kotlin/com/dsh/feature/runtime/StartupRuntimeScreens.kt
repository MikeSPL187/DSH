package com.dsh.feature.runtime

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshCodeBlock
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshLogoWordmark
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshScreenTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTopBar2
import com.dsh.core.designsystem.rememberAnimationsReduced

/** Параметрический орнамент из 35 вращающихся эллипсов (`DSH2.html`: `02-4`, `44-4`). */
@Composable
internal fun OrbitalProgressArt(
    size: Dp = 180.dp,
    tint: Color = Dsh.colors.accent,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val scale = this.size.width / 230f
        val strokeColor = tint.copy(alpha = 0.42f)
        val stroke = Stroke(width = (0.85f * scale).coerceAtLeast(1f))
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        for (i in 0 until 35) {
            val rx = (53f + 0.85f * i) * scale
            val ry = (91f - 0.95f * i) * scale
            rotate(degrees = 3.7f * i, pivot = center) {
                drawOval(
                    color = strokeColor,
                    topLeft = Offset(center.x - rx, center.y - ry),
                    size = Size(rx * 2f, ry * 2f),
                    style = stroke,
                )
            }
        }
    }
}

/**
 * Запуск Host при открытии приложения (`03-3`):
 * - состояние запуска: 7-лепестковый логотип DSH и строка статуса;
 * - состояние сбоя: красный `.circ`, `32sp` заголовок, `.note.r`, тёмный `#161925` `startup.log`,
 *   плоская строка копирования диагностики и кнопки «Повторить» / «Открыть без Host».
 */
@Composable
fun HostStartScreen(
    status: String,
    failed: Boolean = false,
    detail: String? = null,
    logTail: List<String> = emptyList(),
    onRetry: () -> Unit = {},
    onCopyReport: (() -> Unit)? = null,
    onContinue: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    if (!failed) {
        val reduced = rememberAnimationsReduced()
        val p = remember(reduced) { Animatable(if (reduced) 1f else 0f) }
        LaunchedEffect(reduced) { if (!reduced) p.animateTo(1f, DshMotion.swapSpec(false)) }
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(c.bg)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = DshSpace.screenMargin)
                .graphicsLayer { alpha = p.value },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            DshLogoWordmark(markSize = 40.dp)
            Spacer(Modifier.height(18.dp))
            Row(
                Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Spinner(16.dp, 2.dp, c.accent)
                Text(status, style = Dsh.type.body, color = c.soft, textAlign = TextAlign.Center)
            }
        }
        return
    }

    val lines = logTail.takeLast(12)
    Column(modifier = modifier.fillMaxSize().background(c.bg)) {
        DshTopBar2(title = stringResource(R.string.st_setup_bar))
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DshSpace.screenMargin, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DshCircleBadge(size = 42.dp, bg = c.redSoft, ink = c.danger) {
                Icon(DshGlyphs.Alert, contentDescription = null, modifier = Modifier.size(20.dp))
            }
            DshScreenTitle(
                title = stringResource(R.string.st_failed_title),
                subtitle = stringResource(R.string.st_failed_lead),
            )
            if (!detail.isNullOrBlank()) {
                DshNote(text = detail, kind = DshNoteKind.Danger)
            }
            if (lines.isNotEmpty()) {
                DshCodeBlock(
                    code = lines.joinToString("\n"),
                    title = "startup.log",
                    onCopy = onCopyReport,
                )
            }
            if (onCopyReport != null) {
                DshFlatRows {
                    row {
                        DshRow2(
                            title = stringResource(R.string.st_copy),
                            icon = DshGlyphs.Copy,
                            dense = true,
                            onClick = onCopyReport,
                        )
                    }
                }
            }
        }
        Bottom(
            primaryText = stringResource(R.string.ob_retry),
            primaryEnabled = true,
            onPrimary = onRetry,
            altText = onContinue?.let { stringResource(R.string.st_open_anyway) },
            onAlt = { onContinue?.invoke() },
            primaryIcon = DshGlyphs.Refresh,
        )
    }
}

/**
 * Доступ ко всем файлам пропал (`03-1`):
 * снова дать доступ к памяти телефона или перейти в приватную папку внутри DSH.
 */
@Composable
fun StorageAccessScreen(
    onAllow: () -> Unit,
    onPrivate: () -> Unit,
    modifier: Modifier = Modifier,
    onCancel: (() -> Unit)? = null,
    cancelLabel: String? = null,
) {
    if (onCancel != null) {
        BackHandler(onBack = onCancel)
    }
    val c = Dsh.colors
    var shared by rememberSaveable { mutableStateOf(true) }
    Column(modifier = modifier.fillMaxSize().background(c.bg)) {
        DshTopBar2(
            title = stringResource(R.string.st_storage_bar),
            leading = onCancel?.let { cancel ->
                {
                    DshIconButton(
                        icon = DshGlyphs.Left,
                        contentDescription = stringResource(R.string.ob_back),
                        onClick = cancel,
                    )
                }
            },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DshSpace.screenMargin, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            DshScreenTitle(
                title = stringResource(R.string.ob_ws_title),
                subtitle = stringResource(R.string.st_access_lead),
            )
            WorkspaceOptions(shared, { shared = it }, granted = false, dir = 1)
        }
        Bottom(
            primaryText = stringResource(if (shared) R.string.ob_allow else R.string.ob_continue),
            primaryEnabled = true,
            onPrimary = { if (shared) onAllow() else onPrivate() },
            altText = onCancel?.let { cancelLabel ?: stringResource(R.string.ob_skip_linux) },
            onAlt = { onCancel?.invoke() },
            primaryIcon = DshGlyphs.Arrow,
        )
    }
}
