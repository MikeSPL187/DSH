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
    private val lastNotifiedSpeaking = AtomicBoolean(false)
    private val utteranceSeq = AtomicLong(0L)
    private val activeLastUtteranceId = AtomicReference<String?>(null)
    private val mainHandler by lazy { runCatching { Looper.getMainLooper()?.let(::Handler) }.getOrNull() }

    @Volatile
    var onSpeakingChanged: ((Boolean) -> Unit)? = null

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
                        notifySpeakingMain(false)
                        onUnavailable()
                        return@postMain
                    }
                    ready = true
                    tts?.let { e ->
                        e.language = Locale.getDefault()
                        e.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {
                                handleUtteranceStarted(utteranceId)
                            }
                            override fun onDone(utteranceId: String?) {
                                handleUtteranceFinished(utteranceId)
                            }
                            @Deprecated("API < 21")
                            override fun onError(utteranceId: String?) {
                                handleUtteranceAborted(utteranceId)
                            }
                            override fun onError(utteranceId: String?, errorCode: Int) {
                                handleUtteranceAborted(utteranceId)
                            }
                            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                                handleUtteranceAborted(utteranceId)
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

    internal fun handleUtteranceStarted(utteranceId: String?) {
        if (utteranceId == null) return
        val expectedLast = activeLastUtteranceId.get() ?: return
        val prefix = expectedLast.substringBeforeLast('-') + "-"
        if (utteranceId.startsWith(prefix)) {
            speakingFlag.set(true)
            notifySpeakingMain(true)
        }
    }

    internal fun handleUtteranceFinished(utteranceId: String?) {
        if (utteranceId == null) return
        if (activeLastUtteranceId.compareAndSet(utteranceId, null)) {
            speakingFlag.set(false)
            notifySpeakingMain(false)
        }
    }

    internal fun handleUtteranceAborted(utteranceId: String?) {
        if (utteranceId == null) return
        val expectedLast = activeLastUtteranceId.get() ?: return
        val prefix = expectedLast.substringBeforeLast('-') + "-"
        if (utteranceId.startsWith(prefix) && activeLastUtteranceId.compareAndSet(expectedLast, null)) {
            speakingFlag.set(false)
            notifySpeakingMain(false)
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
        notifySpeakingMain(true)
        parts.forEachIndexed { i, chunk ->
            val mode = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            engine.speak(chunk, mode, null, ids[i])
        }
    }

    fun stop() {
        pendingParts = null
        activeLastUtteranceId.set(null)
        val wasSpeaking = speakingFlag.getAndSet(false)
        runCatching { tts?.stop() }
        if (wasSpeaking || lastNotifiedSpeaking.get()) {
            notifySpeakingMain(false)
        }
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

    private fun notifySpeakingMain(active: Boolean) {
        if (lastNotifiedSpeaking.getAndSet(active) != active) {
            postMain { onSpeakingChanged?.invoke(speakingFlag.get()) }
        }
    }

    private fun postMain(block: () -> Unit) {
        val handler = mainHandler
        if (handler != null && Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(block)
        } else {
            block()
        }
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
