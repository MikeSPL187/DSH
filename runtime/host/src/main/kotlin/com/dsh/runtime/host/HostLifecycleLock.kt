package com.dsh.runtime.host

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

/**
 * Запуск и остановка Host по очереди (G-08). Раньше `stop()` не ждал идущего запуска: остановка во время прогрева
 * гасила мост и «завершала» ещё не запущенный процесс, после чего запуск всё равно поднимал Host — восстановление
 * копии и авто-сон писали в файлы живого Host.
 *
 * Остановка сразу помечается ([stopRequested]): идущий запуск видит пометку на своих шагах и сворачивается,
 * а сама остановка выполняется после него, под тем же замком.
 */
internal class HostLifecycleLock {
    private val mutex = Mutex()
    private val pendingStops = AtomicInteger(0)
    private val _stopRequestedFlow = MutableStateFlow(false)

    /** Ждёт ли остановка: запуску пора прекратить и ничего не поднимать. */
    val stopRequested: Boolean get() = pendingStops.get() > 0

    /** Реактивный поток признака ожидающей остановки (для select без polling-задержек, OPT-36). */
    val stopRequestedFlow: StateFlow<Boolean> = _stopRequestedFlow.asStateFlow()

    suspend fun <T> starting(block: suspend () -> T): T = mutex.withLock { block() }

    suspend fun <T> stopping(interruptStarting: Boolean = true, block: suspend () -> T): T {
        if (interruptStarting) {
            pendingStops.incrementAndGet()
            _stopRequestedFlow.value = true
        }
        try {
            return mutex.withLock { block() }
        } finally {
            if (interruptStarting && pendingStops.decrementAndGet() <= 0) {
                _stopRequestedFlow.value = false
            }
        }
    }
}
