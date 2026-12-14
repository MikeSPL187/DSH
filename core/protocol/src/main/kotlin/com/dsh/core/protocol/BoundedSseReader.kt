package com.dsh.core.protocol

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.ResponseBody
import okio.BufferedSource
import java.io.IOException

data class SseEvent(
    val event: String?,
    val data: String,
    val id: String? = null,
)

/**
 * Ограниченный по памяти потоковый читатель SSE с кооперативной отменой корутины,
 * поддержкой `event:`, `id:` и многострочного `data:`.
 */
object BoundedSseReader {
    const val DEFAULT_MAX_LINE_BYTES = 131_072
    // Сырой SSE-поток DeepSeek ~300 байт/токен: 16 МБ хватает на ~50k токенов (рассуждение + ответ).
    const val DEFAULT_MAX_TOTAL_CHARS = 16 * 1024 * 1024
    private const val NEWLINE_BYTE: Byte = '\n'.code.toByte()

    suspend fun read(
        body: ResponseBody,
        maxLineBytes: Int = DEFAULT_MAX_LINE_BYTES,
        maxTotalChars: Int = DEFAULT_MAX_TOTAL_CHARS,
        onEvent: suspend (SseEvent) -> Unit,
    ) {
        read(body.source(), maxLineBytes, maxTotalChars, onEvent)
    }

    suspend fun read(
        source: BufferedSource,
        maxLineBytes: Int = DEFAULT_MAX_LINE_BYTES,
        maxTotalChars: Int = DEFAULT_MAX_TOTAL_CHARS,
        onEvent: suspend (SseEvent) -> Unit,
    ) {
        var totalChars = 0
        var currentEvent: String? = null
        var currentId: String? = null
        val dataLines = ArrayList<String>(4)

        suspend fun flushEvent() {
            if (dataLines.isEmpty()) {
                currentEvent = null
                return
            }
            val joined = dataLines.joinToString("\n")
            val eventName = currentEvent
            val eventId = currentId
            currentEvent = null
            dataLines.clear()
            onEvent(SseEvent(event = eventName, data = joined, id = eventId))
        }

        while (true) {
            currentCoroutineContext().ensureActive()
            val line = readBoundedLine(source, maxLineBytes) ?: break
            totalChars += line.length + 1
            if (totalChars > maxTotalChars) {
                throw IOException("SSE stream exceeds $maxTotalChars chars")
            }

            if (line.isEmpty()) {
                flushEvent()
                continue
            }
            if (line.startsWith(':')) {
                continue
            }
            val colonIdx = line.indexOf(':')
            val field: String
            val value: String
            if (colonIdx < 0) {
                field = line
                value = ""
            } else {
                field = line.substring(0, colonIdx)
                val rawValue = line.substring(colonIdx + 1)
                value = if (rawValue.startsWith(' ')) rawValue.substring(1) else rawValue
            }
            when (field) {
                "event" -> currentEvent = value
                "data" -> dataLines.add(value)
                "id" -> if ('\u0000' !in value) currentId = value
            }
        }

        currentCoroutineContext().ensureActive()
        flushEvent()
    }

    private fun readBoundedLine(source: BufferedSource, maxLineBytes: Int): String? {
        if (source.exhausted()) return null
        val limit = maxLineBytes.toLong()
        val newlineIdx = source.indexOf(NEWLINE_BYTE, 0L, limit + 1L)
        if (newlineIdx >= 0L) {
            if (newlineIdx > limit) {
                throw IOException("SSE line exceeds $maxLineBytes bytes")
            }
            val raw = source.readUtf8(newlineIdx)
            source.skip(1L)
            return raw.removeSuffix("\r")
        }
        source.request(limit + 1L)
        if (source.buffer.size > limit) {
            throw IOException("SSE line exceeds $maxLineBytes bytes")
        }
        return source.readUtf8().removeSuffix("\r")
    }
}
