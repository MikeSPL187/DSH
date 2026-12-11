package com.dsh.core.model

import kotlinx.coroutines.CancellationException

/**
 * Безопасная замена `runCatching` вокруг `suspend`-вызовов:
 * всегда пробрасывает [CancellationException], чтобы не ломать структурную конкурентность корутин.
 */
inline fun <R> runSuspendCatching(block: () -> R): Result<R> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}
