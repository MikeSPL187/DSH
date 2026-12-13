package com.dsh.core.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Lossless stream accumulation; only presentation snapshots are coalesced (default 16 ms = 1 frame @ 60Hz / 2 frames @ 120Hz). */
class StreamingTextBuffer(
    private val scope: CoroutineScope,
    private val lock: Any = Any(),
    private val coalesceMs: Long = DEFAULT_COALESCE_MS,
    private val maxChars: Int = MAX_STREAM_CHARS,
) {
    private val text = StringBuilder()
    private val mutable = MutableStateFlow("")
    val snapshots = mutable.asStateFlow()
    private var pending: Job? = null
    private var generation = 0L

    fun append(delta: String, baseline: Boolean) = synchronized(lock) {
        val wasEmpty = mutable.value.isEmpty()
        if (baseline) text.setLength(0)
        text.append(delta)
        trimToMaxLocked()
        if (wasEmpty && text.isNotEmpty() && pending == null) {
            // Первый непустой чанк публикуется мгновенно (0 мс) для минимального TTFT (OPT-18).
            mutable.value = text.toString()
            return@synchronized
        }
        if (pending == null) {
            val current = generation
            val delayMs = effectiveCoalesceMs(text.length)
            pending = scope.launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
                delay(delayMs)
                synchronized(lock) {
                    if (generation == current) {
                        val snapshot = text.toString()
                        pending = null
                        mutable.value = snapshot
                    }
                }
            }
            pending?.start()
        }
    }

    private fun effectiveCoalesceMs(length: Int): Long {
        if (coalesceMs != DEFAULT_COALESCE_MS) return coalesceMs
        return when {
            length <= ADAPTIVE_TIER_1_CHARS -> DEFAULT_COALESCE_MS
            length <= ADAPTIVE_TIER_2_CHARS -> ADAPTIVE_TIER_2_COALESCE_MS
            else -> ADAPTIVE_TIER_3_COALESCE_MS
        }
    }

    /** Flush any pending buffered text to [snapshots] immediately (e.g. at end of turn). */
    fun flushNow() = synchronized(lock) {
        generation++
        pending?.cancel()
        pending = null
        mutable.value = text.toString()
    }

    /** A session switch or terminal event must invalidate every pending presentation. */
    fun clear() = restore("")

    /** Мгновенно восстановить снимок другой сессии при переключении A -> B -> A. */
    fun restore(snapshot: String) = synchronized(lock) {
        generation++
        pending?.cancel()
        pending = null
        text.setLength(0)
        val bounded = if (snapshot.length > maxChars) {
            val start = snapshot.length - maxChars
            val safeStart = if (start < snapshot.length && Character.isLowSurrogate(snapshot[start])) start + 1 else start
            snapshot.substring(safeStart)
        } else {
            snapshot
        }
        text.append(bounded)
        mutable.value = bounded
    }

    private fun trimToMaxLocked() {
        val overflow = text.length - maxChars
        if (overflow > 0) {
            val cut = if (overflow < text.length && Character.isLowSurrogate(text[overflow])) {
                overflow + 1
            } else {
                overflow
            }
            text.delete(0, cut)
        }
    }

    companion object {
        const val DEFAULT_COALESCE_MS = 16L
        const val ADAPTIVE_TIER_1_CHARS = 8 * 1024
        const val ADAPTIVE_TIER_2_CHARS = 48 * 1024
        const val ADAPTIVE_TIER_2_COALESCE_MS = 32L
        const val ADAPTIVE_TIER_3_COALESCE_MS = 48L
        const val MAX_STREAM_CHARS = 256 * 1024
    }
}
