package com.dsh.core.model

@kotlinx.serialization.Serializable
enum class RunStatus { QUEUED, RUNNING, SUCCEEDED, FAILED, INTERRUPTED, CANCELLED }

/** Режим доставки сообщения во время активного хода агента (`67-4`): в очередь или немедленное уточнение. */
enum class PromptDeliveryMode(val wireValue: String) {
    QUEUE("queue"),
    STEER("steer");

    companion object {
        fun fromWire(raw: String?): PromptDeliveryMode =
            if (raw == STEER.wireValue) STEER else QUEUE
    }
}

/** Durable sequence orders lifecycle events even when a follow stream replays old history. */
data class RunState(
    val status: RunStatus,
    val seq: Long,
    val at: Long,
    val errorCode: String? = null,
    val message: String? = null,
) {
    val terminal: Boolean get() = status !in setOf(RunStatus.QUEUED, RunStatus.RUNNING)
}
