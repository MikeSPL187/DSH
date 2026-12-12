package com.dsh.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Потокобезопасный TTS-чтец для дуплексного голосового режима (`DuplexVoiceController`):
 * - каждый запуск получает уникальный `utteranceId` (`dsh-duplex-<seq>-<chunk>`),
 *   и завершение (`onDone`/`onError`/`onStop`) сбрасывает [isSpeaking] строго для ТЕКУЩЕГО `utteranceId`;
 * - реализует [DefaultLifecycleObserver] и автоматически останавливает воспроизведение на `ON_STOP`.
 */
class DuplexSpeechReader(private val context: Context) : DefaultLifecycleObserver {
    private val speakingFlag = AtomicBoolean(false)
    private val utteranceSeq = AtomicLong(0L)
    private val activeLastUtteranceId = AtomicReference<String?>(null)
    private val mainHandler by lazy { runCatching { Looper.getMainLooper()?.let(::Handler) }.getOrNull() }

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ready = false

    @Volatile
    private var pendingParts: List<String>? = null

    val isSpeaking: Boolean get() = speakingFlag.get()

    /** Передать [text] в `TextToSpeech.speak` с уникальным `utteranceId`. */
    fun speak(text: String, onUnavailable: () -> Unit = {}) {
        stop()
        val parts = splitChunks(text)
        if (parts.isEmpty()) return
        val engine = tts
        if (engine != null && ready) {
            play(engine, parts)
            return
        }
        pendingParts = parts
        speakingFlag.set(true)
        if (engine == null) {
            tts = TextToSpeech(context.applicationContext) { status ->
                postMain {
                    if (status != TextToSpeech.SUCCESS) {
                        speakingFlag.set(false)
                        activeLastUtteranceId.set(null)
                        pendingParts = null
                        tts = null
                        onUnavailable()
                        return@postMain
                    }
                    ready = true
                    tts?.let { e ->
                        e.language = Locale.getDefault()
                        e.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) = Unit
                            override fun onDone(utteranceId: String?) {
                                handleUtteranceFinished(utteranceId)
                            }
                            @Deprecated("API < 21")
                            override fun onError(utteranceId: String?) {
                                handleUtteranceFinished(utteranceId)
                            }
                            override fun onError(utteranceId: String?, errorCode: Int) {
                                handleUtteranceFinished(utteranceId)
                            }
                            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                                handleUtteranceFinished(utteranceId)
                            }
                        })
                        val queued = pendingParts
                        pendingParts = null
                        if (queued != null) play(e, queued)
                    }
                }
            }
        }
    }

    internal fun handleUtteranceFinished(utteranceId: String?) {
        if (utteranceId == null) return
        if (activeLastUtteranceId.compareAndSet(utteranceId, null)) {
            speakingFlag.set(false)
        }
    }

    internal fun nextUtteranceIds(count: Int): List<String> {
        val generation = utteranceSeq.incrementAndGet()
        return List(count) { index -> "dsh-duplex-$generation-$index" }
    }

    private fun play(engine: TextToSpeech, parts: List<String>) {
        val ids = nextUtteranceIds(parts.size)
        activeLastUtteranceId.set(ids.last())
        speakingFlag.set(true)
        parts.forEachIndexed { i, chunk ->
            val mode = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            engine.speak(chunk, mode, null, ids[i])
        }
    }

    fun stop() {
        pendingParts = null
        activeLastUtteranceId.set(null)
        speakingFlag.set(false)
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        stop()
        val engine = tts
        tts = null
        ready = false
        runCatching { engine?.shutdown() }
    }

    override fun onStop(owner: LifecycleOwner) {
        stop()
    }

    private fun postMain(block: () -> Unit) {
        val handler = mainHandler
        if (handler != null) handler.post(block) else block()
    }

    private fun splitChunks(text: String, maxChars: Int = 3_500): List<String> {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return emptyList()
        val result = ArrayList<String>()
        var offset = 0
        while (offset < cleaned.length) {
            val end = minOf(offset + maxChars, cleaned.length)
            result += cleaned.substring(offset, end)
            offset = end
        }
        return result
    }
}
