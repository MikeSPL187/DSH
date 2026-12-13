package com.dsh.runtime.host

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    private val pendingStops = MutableStateFlow(0)

    /** Ждёт ли остановка: запуску пора прекратить и ничего не поднимать. */
    val stopRequested: Boolean get() = pendingStops.value > 0

    /** Реактивный поток признака ожидающей остановки (для select без polling-задержек, OPT-36). */
    val stopRequestedFlow: Flow<Boolean> = pendingStops.map { it > 0 }.distinctUntilChanged()

    suspend fun <T> starting(block: suspend () -> T): T = mutex.withLock { block() }

    suspend fun <T> stopping(interruptStarting: Boolean = true, block: suspend () -> T): T {
        if (interruptStarting) {
            pendingStops.update { it + 1 }
        }
        try {
            return mutex.withLock { block() }
        } finally {
            if (interruptStarting) {
                pendingStops.update { (it - 1).coerceAtLeast(0) }
            }
        }
    }
}
