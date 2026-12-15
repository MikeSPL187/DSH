package com.dsh.plugin.surface

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSheetPanel
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.LocalScreenLocked
import com.dsh.core.designsystem.ScreenLockState
import com.dsh.core.model.SurfaceItem
import com.dsh.plugin.runtimeweb.WebIslandContainer
import kotlin.math.roundToInt

/**
 * Контейнер содержимого плагина (лист поверхности) в Дизайн-системе 2.0.
 */
@Composable
fun SurfaceSheet(
    item: SurfaceItem,
    hostPort: Int,
    token: String? = null,
    onDismissRequest: () -> Unit,
) {
    val c = Dsh.colors
    val islandShape = RoundedCornerShape(DshSpace.noteRadius)
    DshSheetPanel(onDismiss = onDismissRequest) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(520.dp)
                .padding(vertical = 4.dp),
        ) {
            DshSheetTitle(
                text = item.title ?: item.pluginId,
                closeDescription = stringResource(R.string.surface_close),
            )

            Spacer(modifier = Modifier.height(6.dp))

            key(item.pluginId, item.slot, hostPort, token) {
                AndroidView(
                    factory = { ctx ->
                        WebIslandContainer(
                            context = ctx,
                            allowedPort = hostPort,
                        ).apply {
                            loadSurface(surfaceSlot = item.slot, pluginId = item.pluginId, isolated = true, token = token)
                        }
                    },
                    onRelease = { web ->
                        runCatching { web.release() }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(islandShape)
                        .border(1.dp, c.line, islandShape),
                )
            }
        }
    }
}

/**
 * Плавающее окно плагина (перетаскивается, сворачивается в пузырь; одно на плагин).
 * Никогда не монтируется поверх заблокированного экрана (`LocalScreenLocked || ScreenLockState.locked`).
 */
@Composable
fun PluginOverlayContainer(
    item: SurfaceItem,
    hostPort: Int,
    token: String? = null,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (LocalScreenLocked.current || ScreenLockState.locked) return
    var offsetX by remember(item.pluginId, item.slot) { mutableFloatStateOf(100f) }
    var offsetY by remember(item.pluginId, item.slot) { mutableFloatStateOf(300f) }
    var isMinimized by remember(item.pluginId, item.slot) { mutableStateOf(false) }

    val c = Dsh.colors
    val popupShape = RoundedCornerShape(DshSpace.cardRadius)

    Box(
        modifier = modifier
            .offset { IntOffset(safeRoundOffset(offsetX, 100), safeRoundOffset(offsetY, 300)) }
            .pointerInput(item.pluginId, item.slot) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    if (dragAmount.x.isFinite()) offsetX = sanitizeFiniteFloat(offsetX + dragAmount.x, offsetX)
                    if (dragAmount.y.isFinite()) offsetY = sanitizeFiniteFloat(offsetY + dragAmount.y, offsetY)
                }
            },
    ) {
        if (isMinimized) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .shadow(
                        elevation = 6.dp,
                        shape = CircleShape,
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = 0.06f),
                        spotColor = Color.Black.copy(alpha = 0.08f),
                    )
                    .clip(CircleShape)
                    .background(c.bg)
                    .border(1.dp, c.line, CircleShape)
                    .clickable(role = Role.Button, onClick = { isMinimized = false }),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = DshGlyphs.LayoutGrid,
                    contentDescription = stringResource(R.string.surface_expand_overlay),
                    tint = c.ink,
                    modifier = Modifier.size(21.dp),
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .size(width = 280.dp, height = 360.dp)
                    .shadow(
                        elevation = 8.dp,
                        shape = popupShape,
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = 0.08f),
                        spotColor = Color.Black.copy(alpha = 0.10f),
                    )
                    .clip(popupShape)
                    .background(c.bg)
                    .border(1.dp, c.line, popupShape),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = item.title ?: item.pluginId,
                        color = c.ink,
                        style = Dsh.type.callout.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    PanelIconSeat(onClick = { isMinimized = true }) {
                        Icon(
                            imageVector = DshGlyphs.Minus,
                            contentDescription = stringResource(R.string.surface_minimize),
                            tint = c.soft,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    PanelCloseButton(onClick = onClose, label = stringResource(R.string.surface_close))
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                key(item.pluginId, item.slot, hostPort, token) {
                    AndroidView(
                        factory = { ctx ->
                            WebIslandContainer(
                                context = ctx,
                                allowedPort = hostPort,
                            ).apply {
                                loadSurface(surfaceSlot = item.slot, pluginId = item.pluginId, isolated = true, token = token)
                            }
                        },
                        onRelease = { web ->
                            runCatching { web.release() }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

internal fun sanitizeFiniteFloat(value: Float, fallback: Float = 0f): Float =
    if (value.isFinite()) value else fallback

internal fun safeRoundOffset(value: Float, fallback: Int = 0): Int =
    if (value.isFinite()) value.roundToInt() else fallback

@Composable
private fun PanelCloseButton(onClick: () -> Unit, label: String) {
    val c = Dsh.colors
    PanelIconSeat(onClick = onClick) {
        Icon(
            imageVector = DshGlyphs.X,
            contentDescription = label,
            tint = c.soft,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun PanelIconSeat(onClick: () -> Unit, content: @Composable () -> Unit) {
    val c = Dsh.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier = Modifier
            .size(DshSpace.touch)
            .clip(RoundedCornerShape(DshSpace.chipRadius))
            .background(if (pressed) c.low else Color.Transparent)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
        content = { content() },
    )
}
