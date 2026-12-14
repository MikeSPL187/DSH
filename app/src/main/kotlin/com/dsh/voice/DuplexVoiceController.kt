package com.dsh.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.dsh.feature.chat.VoiceVad
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Дуплексный потоковый голосовой контроллер с pure-Kotlin 20ms frame RMS/ZCR VAD:
 * - читает строго по 20ms фрейму (640 байт при 16 kHz mono PCM16);
 * - при обнаружении речи пользователя во время озвучки TTS немедленно вызывает [onBargeInStopTts]
 *   (`< 20ms` barge-in, на 1-м речевом фрейме);
 * - автоматически завершает фразу по тишине и отдаёт WAV в [onUtteranceReady];
 * - жёстко освобождает микрофон и TTS в [onStop] (`ON_STOP` teardown).
 */
class DuplexVoiceController(
    private val isTtsSpeaking: () -> Boolean,
    private val onBargeInStopTts: () -> Unit,
    private val onLevel: (Float) -> Unit = {},
    private val onUtteranceReady: (ByteArray) -> Unit = {},
    private val vad: VoiceVad = VoiceVad(),
    private val onError: () -> Unit = {},
) : DefaultLifecycleObserver {

    /** Динамический лимит байтов одной фразы в байтах PCM16, обновляется из `SpeechCatalog` (DSH-136). */
    @Volatile
    var maxUtterancePcmBytes: Long = 16_000L * 2L * MAX_UTTERANCE_SECONDS

    private val lock = Any()
    private val running = AtomicBoolean(false)
    @Volatile
    private var recorder: AudioRecord? = null
    @Volatile
    private var worker: Thread? = null

    val isActive: Boolean get() = running.get()

    @SuppressLint("MissingPermission")
    fun start(): Boolean = synchronized(lock) {
        if (!running.compareAndSet(false, true)) return true
        val staleAudio = recorder
        val staleWorker = worker
        recorder = null
        worker = null
        if (staleAudio != null) {
            runCatching { staleAudio.stop() }
            runCatching { staleWorker?.join(150) }
            runCatching { staleAudio.release() }
        }
        val minBuf = AudioRecord.getMinBufferSize(
            vad.sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            running.set(false)
            return false
        }
        val bufSize = maxOf(minBuf, vad.frameBytes * 4)
        val audio = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                vad.sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize,
            )
        } catch (_: Exception) {
            running.set(false)
            return false
        }
        if (audio.state != AudioRecord.STATE_INITIALIZED || audio.audioFormat != AudioFormat.ENCODING_PCM_16BIT) {
            runCatching { audio.release() }
            running.set(false)
            return false
        }
        vad.reset()
        try {
            audio.startRecording()
        } catch (_: Exception) {
            runCatching { audio.release() }
            running.set(false)
            return false
        }
        recorder = audio
        worker = Thread({
            val frame = ByteArray(vad.frameBytes)
            val utterancePcm = ByteArrayOutputStream()
            var consecutiveZeroReads = 0
            fun failRecorder() {
                val shouldNotify = running.getAndSet(false)
                val owned = synchronized(lock) {
                    if (recorder === audio) {
                        recorder = null
                        worker = null
                        true
                    } else {
                        false
                    }
                }
                if (owned) {
                    runCatching { audio.stop() }
                    runCatching { audio.release() }
                }
                runCatching { onBargeInStopTts() }
                vad.reset()
                onLevel(0f)
                if (shouldNotify) {
                    runCatching { onError() }
                }
            }
            while (running.get()) {
                val maxUtteranceBytes = maxUtterancePcmBytes.coerceIn(vad.frameBytes.toLong() * 5L, Int.MAX_VALUE.toLong()).toInt()
                val read = runCatching { audio.read(frame, 0, frame.size) }.getOrDefault(-1)
                if (read < 0) {
                    failRecorder()
                    break
                }
                if (read == 0) {
                    consecutiveZeroReads++
                    if (consecutiveZeroReads >= MAX_CONSECUTIVE_ZERO_READS) {
                        failRecorder()
                        break
                    }
                    runCatching { Thread.sleep(ZERO_READ_BACKOFF_MS) }
                    continue
                }
                consecutiveZeroReads = 0
                val ttsNow = isTtsSpeaking()
                val decision = safeProcessPcm16(vad, frame, read, ttsPlaying = ttsNow)
                onLevel((decision.rms * 4.0).coerceIn(0.0, 1.0).toFloat())
                if (decision.bargeInTriggered) {
                    // Немедленная остановка TTS на том же 20ms фрейме (<20ms barge-in).
                    runCatching { onBargeInStopTts() }
                }
                if (decision.speechActive && utterancePcm.size() < maxUtteranceBytes) {
                    val remain = (maxUtteranceBytes - utterancePcm.size()) and 1.inv()
                    val evenBytes = minOf(read, remain) and 1.inv()
                    if (evenBytes > 0) {
                        utterancePcm.write(frame, 0, evenBytes)
                    }
                }
                if ((decision.utteranceEnded || utterancePcm.size() >= maxUtteranceBytes) &&
                    utterancePcm.size() >= vad.frameBytes * 5
                ) {
                    val wav = encodeWav(utterancePcm.toByteArray(), vad.sampleRate)
                    utterancePcm.reset()
                    runCatching { onUtteranceReady(wav) }
                }
            }
        }, "dsh-duplex-vad").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
        true
    }

    /**
     * Неблокирующе переводит контроллер в остановленное состояние и возвращает задачу
     * освобождения `AudioRecord` / `join(worker)` для выполнения на фоновом потоке.
     */
    internal fun detachForTeardown(): (() -> Unit)? {
        val audio: AudioRecord?
        val t: Thread?
        synchronized(lock) {
            running.set(false)
            audio = recorder
            recorder = null
            t = worker
            worker = null
        }
        runCatching { onBargeInStopTts() }
        vad.reset()
        onLevel(0f)
        if (audio == null && t == null) return null
        return {
            try {
                if (audio != null) {
                    runCatching { audio.stop() }
                }
                runCatching { t?.join(250) }
            } finally {
                if (audio != null) {
                    runCatching { audio.release() }
                }
            }
        }
    }

    /** Жёсткая остановка записи, освобождение `AudioRecord`, остановка TTS и сброс VAD. */
    fun teardown() {
        detachForTeardown()?.invoke()
    }

    /** Обязательный teardown микрофона и TTS при уходе экрана/приложения в `ON_STOP` без блокировки Main Thread. */
    override fun onStop(owner: LifecycleOwner) {
        val cleanup = detachForTeardown() ?: return
        Thread(cleanup, "dsh-duplex-teardown").apply {
            isDaemon = true
            start()
        }
    }

    companion object {
        private const val MAX_UTTERANCE_SECONDS = 60
        private const val ZERO_READ_BACKOFF_MS = 5L
        private const val MAX_CONSECUTIVE_ZERO_READS = 200

        /**
         * Безопасная обёртка над [VoiceVad.processPcm16]: проверяет `length >= 0` (защита от
         * отрицательных кодов ошибок `AudioRecord.read`, таких как `ERROR_INVALID_OPERATION`).
         */
        internal fun safeProcessPcm16(
            vad: VoiceVad,
            bytes: ByteArray,
            length: Int = bytes.size,
            ttsPlaying: Boolean = false,
        ): VoiceVad.VadDecision {
            if (length <= 0) {
                return VoiceVad.VadDecision(
                    rms = 0.0,
                    zcr = 0.0,
                    noiseFloor = vad.noiseFloor,
                    speechActive = vad.inSpeech,
                    bargeInTriggered = false,
                    utteranceStarted = false,
                    utteranceEnded = false,
                )
            }
            return vad.processPcm16(bytes, length.coerceAtMost(bytes.size), ttsPlaying = ttsPlaying)
        }
        internal fun encodeWav(data: ByteArray, sampleRate: Int): ByteArray {
            val total = data.size
            val header = ByteArray(44)
            fun u32(offset: Int, value: Int) {
                header[offset] = (value and 0xFF).toByte()
                header[offset + 1] = ((value shr 8) and 0xFF).toByte()
                header[offset + 2] = ((value shr 16) and 0xFF).toByte()
                header[offset + 3] = ((value shr 24) and 0xFF).toByte()
            }
            fun u16(offset: Int, value: Int) {
                header[offset] = (value and 0xFF).toByte()
                header[offset + 1] = ((value shr 8) and 0xFF).toByte()
            }
            "RIFF".forEachIndexed { idx, ch -> header[idx] = ch.code.toByte() }
            u32(4, 36 + total)
            "WAVE".forEachIndexed { idx, ch -> header[8 + idx] = ch.code.toByte() }
            "fmt ".forEachIndexed { idx, ch -> header[12 + idx] = ch.code.toByte() }
            u32(16, 16)
            u16(20, 1)
            u16(22, 1)
            u32(24, sampleRate)
            u32(28, sampleRate * 2)
            u16(32, 2)
            u16(34, 16)
            "data".forEachIndexed { idx, ch -> header[36 + idx] = ch.code.toByte() }
            u32(40, total)
            return header + data
        }
    }
}
