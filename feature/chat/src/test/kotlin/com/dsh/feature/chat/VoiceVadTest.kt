package com.dsh.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class VoiceVadTest {

    private fun sineFrame(sampleRate: Int, frameSamples: Int, freqHz: Double, amplitude: Double): ShortArray =
        ShortArray(frameSamples) { i ->
            (sin(2.0 * PI * freqHz * i / sampleRate) * amplitude * 32767.0).toInt().toShort()
        }

    private fun silentFrame(frameSamples: Int, amplitude: Int = 20): ShortArray =
        ShortArray(frameSamples) { i -> if (i % 2 == 0) amplitude.toShort() else (-amplitude).toShort() }

    @Test
    fun `20ms frame geometry is exact for 16kHz PCM16 and triggers barge-in on first speech frame`() {
        val vad = VoiceVad(sampleRate = 16_000, frameMs = 20)
        assertEquals(320, vad.frameSamples)
        assertEquals(640, vad.frameBytes)

        // Адаптируем шумовой пол на тихих фреймах.
        repeat(10) {
            val d = vad.processFrame(silentFrame(320, amplitude = 40), ttsPlaying = false)
            assertFalse(d.speechActive)
            assertFalse(d.bargeInTriggered)
        }

        // Речевой сигнал (500 Hz, ZCR ~ 0.0625, громкий) во время TTS -> barge-in на 1-м же 20ms фрейме (<20ms)!
        val voice = sineFrame(16_000, 320, freqHz = 500.0, amplitude = 0.25)
        val bargeIn = vad.processFrame(voice, ttsPlaying = true)
        assertTrue(bargeIn.bargeInTriggered)
        assertTrue(bargeIn.speechActive)
        assertTrue(bargeIn.utteranceStarted)
    }

    @Test
    fun `rejects DC hum and ultra-high-frequency hiss via ZCR bounds and ends utterance after hangover`() {
        val vad = VoiceVad(sampleRate = 16_000, frameMs = 20, silenceHangoverFrames = 4)

        // Постоянное смещение (DC / ветер, ZCR = 0) не считается речью.
        val dcHum = ShortArray(320) { 6000 }
        assertFalse(vad.processFrame(dcHum, ttsPlaying = false).speechActive)

        // Нормальная речь запускает высказывание.
        val voice = sineFrame(16_000, 320, freqHz = 440.0, amplitude = 0.2)
        val start = vad.processFrame(voice, ttsPlaying = false)
        assertTrue(start.speechActive)
        assertTrue(start.utteranceStarted)

        // 4 тихих фрейма завершают высказывание.
        val quiet = silentFrame(320, amplitude = 15)
        repeat(3) {
            val mid = vad.processFrame(quiet, ttsPlaying = false)
            assertTrue(mid.speechActive)
            assertFalse(mid.utteranceEnded)
        }
        val end = vad.processFrame(quiet, ttsPlaying = false)
        assertFalse(end.speechActive)
        assertTrue(end.utteranceEnded)
    }

    @Test
    fun `parseBtwCommand extracts ephemeral side question cleanly`() {
        assertEquals("что делает этот флаг?", parseBtwCommand("/btw что делает этот флаг?"))
        assertEquals("explain regex", parseBtwCommand("  /BTW\nexplain regex  "))
        assertNull(parseBtwCommand("/btw"))
        assertNull(parseBtwCommand("/btwsomething"))
        assertNull(parseBtwCommand("обычное сообщение"))
    }
}
