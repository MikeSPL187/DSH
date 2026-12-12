package com.dsh.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Запись для голосового ввода: 16 кГц, моно, PCM16 (`AudioFormat.ENCODING_PCM_16BIT`).
 *
 * Веб-версия пишет через `MediaRecorder`, затем `decodeAudioData` и `OfflineAudioContext`
 * пересчитывает в WAV 16 кГц моно PCM16; на Android `AudioRecord` сразу пишет с нужной
 * частотой без пересчёта, на выходе тот же WAV (`speech/transcribe` Host
 * принимает только его).
 */
internal class VoiceRecorder {
    /** Частота дискретизации — как требует Host. */
    private val sampleRate = 16_000
    private val encoding = AudioFormat.ENCODING_PCM_16BIT
    private val channelConfig = AudioFormat.CHANNEL_IN_MONO

    private val lock = Any()
    private var record: AudioRecord? = null
    private var worker: Thread? = null
    private var pcm: ByteArrayOutputStream? = null

    private val running = AtomicBoolean(false)

    /** Уровень записи (RMS 0..1 для индикатора). */
    @Volatile
    var onLevel: ((Float) -> Unit)? = null

    /**
     * Начать запись.
     * @returns удалось ли начать (нет микрофона или он занят — false).
     */
    @SuppressLint("MissingPermission")
    fun start(): Boolean = synchronized(lock) {
        if (running.get()) return true
        val minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelConfig, encoding)
        if (minBuffer <= 0) return false
        val bufferSize = minBuffer * 2
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                channelConfig,
                encoding,
                bufferSize,
            )
        } catch (_: Exception) {
            return false
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED || recorder.audioFormat != AudioFormat.ENCODING_PCM_16BIT) {
            runCatching { recorder.release() }
            return false
        }
        val output = ByteArrayOutputStream()
        try {
            recorder.startRecording()
        } catch (_: Exception) {
            runCatching { recorder.release() }
            return false
        }
        pcm = output
        record = recorder
        running.set(true)
        worker = Thread({
            val buffer = ByteArray(minBuffer)
            while (running.get()) {
                val read = runCatching { recorder.read(buffer, 0, buffer.size) }.getOrDefault(-1)
                if (read < 0) {
                    running.set(false)
                    break
                }
                if (read > 0) {
                    val evenBytes = read and 1.inv()
                    if (evenBytes > 0) {
                        output.write(buffer, 0, evenBytes)
                        // Уровень RMS: корень из среднего квадрата отсчётов PCM16, в диапазоне 0..1.
                        var sum = 0.0
                        var index = 0
                        val samplePairs = evenBytes / 2
                        while (index + 1 < evenBytes) {
                            val sample = ((buffer[index + 1].toInt() shl 8) or (buffer[index].toInt() and 0xFF)).toShort()
                            val value = sample / 32768.0
                            sum += value * value
                            index += 2
                        }
                        val rms = if (samplePairs > 0) kotlin.math.sqrt(sum / samplePairs) else 0.0
                        onLevel?.invoke((rms * 4).coerceIn(0.0, 1.0).toFloat())
                    }
                }
            }
        }, "dsh-voice-recorder").apply {
            start()
        }
        true
    }

    /**
     * Закончить запись и вернуть WAV 16 кГц моно PCM16.
     * @returns WAV; null — ничего не записано.
     */
    fun stop(): ByteArray? {
        val recorder: AudioRecord?
        val thread: Thread?
        val output: ByteArrayOutputStream?
        synchronized(lock) {
            if (!running.getAndSet(false)) return null
            recorder = record
            record = null
            thread = worker
            worker = null
            output = pcm
            pcm = null
        }
        try {
            // Сначала stop(), чтобы разблокировать audio.read() до join(), затем освобождение в finally.
            if (recorder != null) {
                runCatching { recorder.stop() }
            }
            runCatching { thread?.join(300) }
        } finally {
            if (recorder != null) {
                runCatching { recorder.release() }
            }
            onLevel?.invoke(0f)
        }
        val data = output?.toByteArray()
        if (data == null || data.size < 320) return null
        return encodeWav(data)
    }

    /** Отбросить текущую запись. */
    fun cancel() {
        val recorder: AudioRecord?
        val thread: Thread?
        synchronized(lock) {
            if (!running.getAndSet(false)) return
            recorder = record
            record = null
            thread = worker
            worker = null
            pcm = null
        }
        try {
            if (recorder != null) {
                runCatching { recorder.stop() }
            }
            runCatching { thread?.join(200) }
        } finally {
            if (recorder != null) {
                runCatching { recorder.release() }
            }
            onLevel?.invoke(0f)
        }
    }

    /** Обернуть сырые PCM16 в WAV со стандартным заголовком 44 байта. */
    private fun encodeWav(data: ByteArray): ByteArray {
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
        "RIFF".forEachIndexed { index, char -> header[index] = char.code.toByte() }
        u32(4, 36 + total)
        "WAVE".forEachIndexed { index, char -> header[8 + index] = char.code.toByte() }
        "fmt ".forEachIndexed { index, char -> header[12 + index] = char.code.toByte() }
        u32(16, 16)
        u16(20, 1) // PCM
        u16(22, 1) // mono
        u32(24, sampleRate)
        u32(28, sampleRate * 2) // byte rate = sampleRate * blockAlign
        u16(32, 2) // block align
        u16(34, 16) // bits per sample
        "data".forEachIndexed { index, char -> header[36 + index] = char.code.toByte() }
        u32(40, total)
        return header + data
    }
}
