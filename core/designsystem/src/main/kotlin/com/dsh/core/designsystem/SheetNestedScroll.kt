package com.dsh.core.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Координирует вертикальную прокрутку содержимого листа и смахивание вниз для закрытия.
 */
@Composable
fun rememberSheetDismissNestedScroll(
    scrollState: ScrollState,
    drag: Animatable<Float, AnimationVector1D>,
    heightProvider: () -> Int,
    onDismiss: () -> Unit,
    scope: CoroutineScope,
): NestedScrollConnection {
    val latestHeightProvider by rememberUpdatedState(heightProvider)
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestReduced by rememberUpdatedState(rememberAnimationsReduced())
    return remember(scrollState, drag, scope) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val current = drag.value
                if (current > 0f && available.y < 0f) {
                    val next = (current + available.y).coerceAtLeast(0f)
                    val consumedY = next - current
                    scope.launch { drag.snapTo(next) }
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f && scrollState.value == 0) {
                    val next = (drag.value + available.y).coerceAtLeast(0f)
                    scope.launch { drag.snapTo(next) }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (drag.value > 0f) {
                    settleSheetDrag(drag, latestHeightProvider(), available.y, latestReduced, latestOnDismiss)
                    return available
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (drag.value > 0f) {
                    settleSheetDrag(drag, latestHeightProvider(), available.y, latestReduced, latestOnDismiss)
                }
                return Velocity.Zero
            }
        }
    }
}

private suspend fun settleSheetDrag(
    drag: Animatable<Float, AnimationVector1D>,
    height: Int,
    velocityY: Float,
    reduced: Boolean,
    onDismiss: () -> Unit,
) {
    if (drag.value > height.coerceAtLeast(1) * 0.25f || velocityY > 1800f) {
        onDismiss()
    } else {
        drag.animateTo(0f, DshMotion.swapSpec(reduced))
    }
}

/** Ручка листа `.handle` Дизайн-системы 2.0 (`40×4dp`, цвет `line`). */
@Composable
fun SheetGrabHandle(
    drag: Animatable<Float, AnimationVector1D>,
    heightProvider: () -> Int,
    onDismiss: () -> Unit,
    scope: CoroutineScope,
    modifier: Modifier = Modifier,
    closeLabel: String? = null,
) {
    val label = closeLabel?.takeIf { it.isNotBlank() }
    val latestHeightProvider by rememberUpdatedState(heightProvider)
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestReduced by rememberUpdatedState(rememberAnimationsReduced())
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(22.dp)
            .then(
                if (label != null) {
                    Modifier.semantics {
                        contentDescription = label
                        role = Role.Button
                        onClick(label = label) { latestOnDismiss(); true }
                    }
                } else {
                    Modifier
                },
            )
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { d ->
                    scope.launch { drag.snapTo((drag.value + d).coerceAtLeast(0f)) }
                },
                onDragStopped = { v ->
                    settleSheetDrag(drag, latestHeightProvider(), v, latestReduced, latestOnDismiss)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = 40.dp, height = 4.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(Dsh.colors.line),
        )
    }
}
