package com.dsh.core.data

import com.dsh.core.protocol.ANSWER_TIMEOUT_MS
import com.dsh.core.protocol.DshClientProtocol
import com.dsh.core.protocol.ForwardedWaterfall
import com.dsh.core.protocol.QUESTION_TIMEOUT_MS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Запросы агента к пользователю: одобрение действия (`approval/request`) и вопросы
 * (`user-questions/request`). Остальные запросы waterfall Host решает сам.
 */
class ApprovalsRepository internal constructor(
    private val client: DshClientProtocol,
    private val scope: CoroutineScope,
) {
    private val _pendingApprovalsFlow = MutableStateFlow<List<ForwardedWaterfall>>(emptyList())
    val pendingWaterfallApprovalsFlow: StateFlow<List<ForwardedWaterfall>> = _pendingApprovalsFlow.asStateFlow()

    private val _pendingQuestionsFlow = MutableStateFlow<List<ForwardedWaterfall>>(emptyList())
    val pendingQuestionsFlow: StateFlow<List<ForwardedWaterfall>> = _pendingQuestionsFlow.asStateFlow()

    /**
     * Ответ на запрос одобрения без участия пользователя: true — разрешить, false — отклонить,
     * null — спросить, как обычно. Так работают режимы инструментов «Сразу» и «Выкл.».
     */
    @Volatile
    var approvalPolicy: ((ForwardedWaterfall) -> Boolean?)? = null

    /** Итог каждого запроса одобрения: (запрос, разрешён, ответил ли пользователь сам). */
    private val _approvalOutcomes = MutableSharedFlow<Triple<ForwardedWaterfall, Boolean, Boolean>>(extraBufferCapacity = 64)
    val approvalOutcomes: SharedFlow<Triple<ForwardedWaterfall, Boolean, Boolean>> = _approvalOutcomes.asSharedFlow()

    /** Активные таймеры удержания по `(hostId, eventId)` — отменяются при ответе, повторе или очистке. */
    private val holdJobs = ConcurrentHashMap<Pair<String, String>, Job>()

    /** Ответ пользователя на запрос одобрения: `allowed-once` или `rejected`. */
    suspend fun respondApprovalWaterfall(hostId: String, eventId: String, approved: Boolean) {
        cancelHold(hostId, eventId)
        _pendingApprovalsFlow.value.firstOrNull { it.hostId == hostId && it.eventId == eventId }
            ?.let { _approvalOutcomes.tryEmit(Triple(it, approved, true)) }
        _pendingApprovalsFlow.update { list -> list.filterNot { it.hostId == hostId && it.eventId == eventId } }
        client.answerWaterfall(hostId, eventId, approvalAnswer(approved))
    }

    /** Ответ на вопрос агента: `{answers:[{id,selected:[label],custom?}]}`. */
    suspend fun respondUserQuestion(hostId: String, eventId: String, answersJson: String) {
        cancelHold(hostId, eventId)
        _pendingQuestionsFlow.update { list -> list.filterNot { it.hostId == hostId && it.eventId == eventId } }
        client.answerWaterfall(hostId, eventId, answersJson)
    }

    /** Очистить и отклонить все висящие запросы конкретной сессии (например, при завершении автоматизации). */
    suspend fun clearSession(hostId: String, agentId: String) {
        val approvals = _pendingApprovalsFlow.value.filter { it.hostId == hostId && it.agentId == agentId }
        val questions = _pendingQuestionsFlow.value.filter { it.hostId == hostId && it.agentId == agentId }
        approvals.forEach { cancelHold(it.hostId, it.eventId) }
        questions.forEach { cancelHold(it.hostId, it.eventId) }
        _pendingApprovalsFlow.update { list -> list.filterNot { it.hostId == hostId && it.agentId == agentId } }
        _pendingQuestionsFlow.update { list -> list.filterNot { it.hostId == hostId && it.agentId == agentId } }
        approvals.forEach { runCatching { client.answerWaterfall(it.hostId, it.eventId, approvalAnswer(false)) } }
        questions.forEach { runCatching { client.answerWaterfall(it.hostId, it.eventId, "{\"answers\":[]}") } }
    }

    /** Новый запрос от Host. */
    internal suspend fun onWaterfall(hostId: String, waterfall: ForwardedWaterfall) {
        when (waterfall.event) {
            "approval/request" -> {
                val auto = runCatching { approvalPolicy?.invoke(waterfall) }.getOrNull()
                if (auto != null) {
                    _approvalOutcomes.tryEmit(Triple(waterfall, auto, false))
                    client.answerWaterfall(hostId, waterfall.eventId, approvalAnswer(auto))
                } else {
                    // К сроку без ответа клиент уже отправил Host `next` (запрос отклонён):
                    // окно убирается, иначе «Разрешить» на просроченном запросе ничего не сделает.
                    hold(_pendingApprovalsFlow, waterfall, ANSWER_TIMEOUT_MS)
                }
            }
            "user-questions/request" -> hold(_pendingQuestionsFlow, waterfall, QUESTION_TIMEOUT_MS)
            else -> client.answerWaterfall(hostId, waterfall.eventId, null)
        }
    }

    private fun hold(flow: MutableStateFlow<List<ForwardedWaterfall>>, waterfall: ForwardedWaterfall, timeoutMs: Long) {
        val key = waterfall.hostId to waterfall.eventId
        flow.update { list -> list.filterNot { it.hostId == waterfall.hostId && it.eventId == waterfall.eventId } + waterfall }
        var launched: Job? = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                delay(timeoutMs)
                flow.update { list -> list.filterNot { it.hostId == waterfall.hostId && it.eventId == waterfall.eventId } }
            } finally {
                launched?.let { holdJobs.remove(key, it) }
            }
        }
        launched = job
        holdJobs.put(key, job)?.cancel()
        job.start()
    }

    private fun cancelHold(hostId: String, eventId: String) {
        holdJobs.remove(hostId to eventId)?.cancel()
    }

    internal fun activeHoldCount(): Int = holdJobs.size

    private fun approvalAnswer(approved: Boolean) = if (approved) "\"allowed-once\"" else "\"rejected\""
}
