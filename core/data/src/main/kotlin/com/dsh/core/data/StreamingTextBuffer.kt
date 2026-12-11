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
internal class StreamingTextBuffer(
    private val scope: CoroutineScope,
    private val lock: Any = Any(),
    private val coalesceMs: Long = DEFAULT_COALESCE_MS,
) {
    private val text = StringBuilder()
    private val mutable = MutableStateFlow("")
    val snapshots = mutable.asStateFlow()
    private var pending: Job? = null
    private var generation = 0L

    fun append(delta: String, baseline: Boolean) = synchronized(lock) {
        if (baseline) text.setLength(0)
        text.append(delta)
        if (pending == null) {
            val current = generation
            pending = scope.launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
                delay(coalesceMs)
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

    /** A session switch or terminal event must invalidate every pending presentation. */
    fun clear() = restore("")

    /** Мгновенно восстановить снимок другой сессии при переключении A -> B -> A. */
    fun restore(snapshot: String) = synchronized(lock) {
        generation++
        pending?.cancel()
        pending = null
        text.setLength(0)
        text.append(snapshot)
        mutable.value = snapshot
    }

    companion object {
        const val DEFAULT_COALESCE_MS = 16L
    }
}
