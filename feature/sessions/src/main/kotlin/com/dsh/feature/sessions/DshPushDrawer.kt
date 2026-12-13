package com.dsh.feature.sessions

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshMotion
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Открыто ли меню. `open()` / `close()` — как у состояния выдвижного меню Material. */
@Stable
class DshDrawerState {
    var isOpen by mutableStateOf(false)
        private set

    fun open() { isOpen = true }
    fun close() { isOpen = false }
}

/**
 * «Выдвижение» меню: чат сдвигается на ширину меню (86 %), уменьшается до 0,92
 * и скругляется (30 dp); меню въезжает слева с проявлением.
 */
@Composable
fun DshPushDrawer(state: DshDrawerState, drawer: @Composable () -> Unit, content: @Composable () -> Unit) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    BackHandler(enabled = state.isOpen) { state.close() }
    BoxWithConstraints(Modifier.fillMaxSize().background(c.bg)) {
        val w = with(LocalDensity.current) { (maxWidth * 0.86f).toPx() }
        val prog = remember { Animatable(0f) }
        var dragging by remember { mutableStateOf(false) }
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(state.isOpen) {
            keyboard?.hide()
            if (!dragging) prog.animateTo(if (state.isOpen) 1f else 0f, DshMotion.smooth())
        }
        fun settle(open: Boolean) {
            dragging = false
            if (open) state.open() else state.close()
            scope.launch { prog.animateTo(if (open) 1f else 0f, DshMotion.smooth()) }
        }
        val currentWidthPx by rememberUpdatedState(w)
        val currentState by rememberUpdatedState(state)
        val p = prog.value
        val openOrVisible = state.isOpen || p > 0f
        val drawerMaxWidth = maxWidth
        Box(
            Modifier.width(drawerMaxWidth * 0.86f).fillMaxHeight()
                .graphicsLayer { translationX = -0.3f * size.width * (1f - p); alpha = p },
        ) { if (p > 0.001f) drawer() }
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                translationX = w * p
                val s = 1f - 0.08f * p
                scaleX = s; scaleY = s
                transformOrigin = TransformOrigin(0f, 0.5f)
                shape = RoundedCornerShape((30 * p).dp)
                clip = p > 0f
                shadowElevation = if (p > 0f) 28.dp.toPx() * p else 0f
            },
        ) {
            content()
            Box(
                Modifier.align(Alignment.CenterStart).fillMaxHeight().width(if (openOrVisible) drawerMaxWidth else 24.dp)
                    .pointerInput(Unit) {
                        val touchSlop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val wasOpen = currentState.isOpen || prog.value > 0f
                            var totalDx = 0f; var totalDy = 0f; var isDragging = false; var cancelled = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    if (isDragging) settle(prog.value > 0.5f) else if (wasOpen && !cancelled) { change.consume(); settle(false) }
                                    break
                                }
                                val delta = change.positionChange()
                                if (!isDragging) {
                                    totalDx += delta.x; totalDy += delta.y
                                    if (abs(totalDx) > touchSlop && abs(totalDx) > abs(totalDy)) {
                                        if (wasOpen || totalDx > 0f) {
                                            isDragging = true; dragging = true; change.consume()
                                            val widthPx = currentWidthPx
                                            if (widthPx > 0f) scope.launch { prog.snapTo((prog.value + totalDx / widthPx).coerceIn(0f, 1f)) }
                                        } else cancelled = true
                                    } else if (abs(totalDy) > touchSlop) cancelled = true
                                } else {
                                    change.consume()
                                    val widthPx = currentWidthPx
                                    if (widthPx > 0f) scope.launch { prog.snapTo((prog.value + delta.x / widthPx).coerceIn(0f, 1f)) }
                                }
                            }
                            if (isDragging && dragging) settle(currentState.isOpen)
                        }
                    },
            )
        }
    }
}
