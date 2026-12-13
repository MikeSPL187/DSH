package com.dsh

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Реактивный тик смены календарных суток, часового пояса (`ACTION_DATE_CHANGED`,
 * `ACTION_TIMEZONE_CHANGED`, `ACTION_TIME_CHANGED`) и возврата экрана (`ON_RESUME`) (DSH-153).
 */
@Composable
internal fun rememberDayBoundaryTick(): Int {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var tick by remember { mutableIntStateOf(0) }

    DisposableEffect(context, lifecycle) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                tick += 1
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        var resumeState = DayBoundaryResumeState(dayStamp = currentDayStamp(), tick = tick)
        val observer = LifecycleEventObserver { _, event ->
            val next = nextDayBoundaryOnLifecycleEvent(
                current = resumeState.copy(tick = tick),
                event = event,
                nowStamp = currentDayStamp(),
            )
            if (next.tick != tick) {
                tick = next.tick
            }
            resumeState = next
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    LaunchedEffect(tick) {
        val zone = ZoneId.systemDefault()
        val now = ZonedDateTime.now(zone)
        val nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay(zone)
        val waitMs = java.time.Duration.between(now, nextMidnight).toMillis().coerceAtLeast(1_000L)
        delay(waitMs + 500L)
        tick += 1
    }

    return tick
}

internal data class DayBoundaryResumeState(
    val dayStamp: String,
    val tick: Int,
)

/**
 * Рассчитать состояние тика при жизненном событии [event] (DSH-153).
 * На `ON_RESUME` всегда инкрементирует `tick` и обновляет штамп даты/пояса,
 * чтобы пересчитать таймер до полуночи и перечитать сводку расхода после deep sleep.
 */
internal fun nextDayBoundaryOnLifecycleEvent(
    current: DayBoundaryResumeState,
    event: Lifecycle.Event,
    nowStamp: String,
): DayBoundaryResumeState = if (event == Lifecycle.Event.ON_RESUME) {
    DayBoundaryResumeState(dayStamp = nowStamp, tick = current.tick + 1)
} else {
    current
}

internal fun currentDayStamp(
    date: LocalDate = LocalDate.now(ZoneId.systemDefault()),
    zone: ZoneId = ZoneId.systemDefault(),
): String = "$date|${zone.id}"
