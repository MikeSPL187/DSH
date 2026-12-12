package com.dsh.feature.chat

import kotlin.math.sqrt

/**
 * Pure-Kotlin 20ms frame RMS + Zero-Crossing Rate (ZCR) детектор голосовой активности (VAD)
 * с адаптивным шумовым порогом (`noiseFloor`) и мгновенным (`< 20ms`, на 1-м речевом фрейме)
 * обнаружением перебивания (barge-in) во время озвучки TTS.
 */
class VoiceVad(
    val sampleRate: Int = 16_000,
    val frameMs: Int = 20,
    private val minFloor: Double = 0.006,
    private val speechMultiplier: Double = 2.6,
    private val bargeInMultiplier: Double = 3.2,
    private val minSpeechRms: Double = 0.022,
    private val minBargeInRms: Double = 0.032,
    private val minZcr: Double = 0.015,
    private val maxZcr: Double = 0.45,
    private val noiseAlpha: Double = 0.05,
    private val silenceHangoverFrames: Int = 35, // 35 * 20ms = 700ms
) {
    /** Число сэмплов в одном 20ms фрейме (320 для 16 kHz). */
    val frameSamples: Int = (sampleRate * frameMs) / 1000

    /** Число байт PCM16 в одном 20ms фрейме (640 для 16 kHz). */
    val frameBytes: Int = frameSamples * 2

    data class VadDecision(
        val rms: Double,
        val zcr: Double,
        val noiseFloor: Double,
        val speechActive: Boolean,
        val bargeInTriggered: Boolean,
        val utteranceStarted: Boolean,
        val utteranceEnded: Boolean,
    )

    var noiseFloor: Double = minFloor
        private set

    var inSpeech: Boolean = false
        private set

    private var silenceFrames: Int = 0

    fun reset() {
        noiseFloor = minFloor
        inSpeech = false
        silenceFrames = 0
    }

    /** Обработать один PCM16 LE 20ms фрейм из `ByteArray`. Защищено от отрицательных кодов `AudioRecord.read`. */
    fun processPcm16(bytes: ByteArray, length: Int = bytes.size, ttsPlaying: Boolean = false): VadDecision {
        if (length <= 0 || bytes.isEmpty()) {
            return VadDecision(0.0, 0.0, noiseFloor, inSpeech, false, false, false)
        }
        val safeLength = length.coerceAtMost(bytes.size)
        val count = safeLength / 2
        if (count <= 0) {
            return VadDecision(0.0, 0.0, noiseFloor, inSpeech, false, false, false)
        }
        val samples = ShortArray(count)
        var i = 0
        var sIdx = 0
        while (i + 1 < count * 2) {
            samples[sIdx++] = ((bytes[i + 1].toInt() shl 8) or (bytes[i].toInt() and 0xFF)).toShort()
            i += 2
        }
        return processFrame(samples, ttsPlaying = ttsPlaying)
    }

    /**
     * Обработать один 20ms фрейм PCM16.
     * При [ttsPlaying] = true barge-in срабатывает немедленно на первом же речевом фрейме (<= 20ms).
     */
    fun processFrame(samples: ShortArray, ttsPlaying: Boolean = false): VadDecision {
        if (samples.isEmpty()) {
            return VadDecision(0.0, 0.0, noiseFloor, false, false, false, false)
        }
        var sumSq = 0.0
        var crossings = 0
        var prevSign = samples[0] >= 0
        for (i in samples.indices) {
            val norm = samples[i] / 32768.0
            sumSq += norm * norm
            if (i > 0) {
                val sign = samples[i] >= 0
                if (sign != prevSign) {
                    crossings++
                    prevSign = sign
                }
            }
        }
        val rms = sqrt(sumSq / samples.size)
        val zcr = if (samples.size > 1) crossings.toDouble() / (samples.size - 1) else 0.0
        val zcrVoiceLike = zcr in minZcr..maxZcr

        val speechThreshold = maxOf(noiseFloor * speechMultiplier, minSpeechRms)
        val bargeInThreshold = maxOf(noiseFloor * bargeInMultiplier, minBargeInRms)

        val isVoiceFrame = if (ttsPlaying) {
            rms >= bargeInThreshold && zcrVoiceLike
        } else {
            rms >= speechThreshold && zcrVoiceLike
        }

        val bargeInTriggered = ttsPlaying && isVoiceFrame
        var utteranceStarted = false
        var utteranceEnded = false

        if (isVoiceFrame) {
            silenceFrames = 0
            if (!inSpeech) {
                inSpeech = true
                utteranceStarted = true
            }
        } else {
            // Адаптивно обновляем noiseFloor только на не-речевых фреймах и когда TTS молчит.
            if (!ttsPlaying) {
                val clamped = rms.coerceIn(minFloor, 0.15)
                noiseFloor = (noiseFloor * (1.0 - noiseAlpha) + clamped * noiseAlpha).coerceAtLeast(minFloor)
            }
            if (inSpeech) {
                silenceFrames++
                if (silenceFrames >= silenceHangoverFrames) {
                    inSpeech = false
                    silenceFrames = 0
                    utteranceEnded = true
                }
            }
        }

        return VadDecision(
            rms = rms,
            zcr = zcr,
            noiseFloor = noiseFloor,
            speechActive = inSpeech,
            bargeInTriggered = bargeInTriggered,
            utteranceStarted = utteranceStarted,
            utteranceEnded = utteranceEnded,
        )
    }
}
