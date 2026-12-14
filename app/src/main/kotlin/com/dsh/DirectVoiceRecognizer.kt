package com.dsh

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * 0ms локальный голосовой ввод через встроенный [SpeechRecognizer] Android,
 * используемый в Direct/Incognito и когда Linux Host не запущен.
 */
internal class DirectVoiceRecognizer(
    private val context: Context,
) {
    private val uiHandler = runCatching { Looper.getMainLooper()?.let(::Handler) }.getOrNull()
    private var engine: SpeechRecognizer? = null
    @Volatile
    private var listening = false
    @Volatile
    private var lastPartial = ""

    val isActive: Boolean get() = listening

    private fun runOnMain(action: () -> Unit) {
        val h = uiHandler
        if (h != null && Looper.myLooper() != Looper.getMainLooper()) {
            h.post(action)
        } else {
            action()
        }
    }

    fun startListening(
        onLevel: (Float) -> Unit,
        onTranscript: (String) -> Unit,
        onFailure: (String) -> Unit,
    ): Boolean {
        if (!isAvailable(context)) return false
        lastPartial = ""
        listening = true
        runOnMain {
            releaseEngine()
            val sr = runCatching { SpeechRecognizer.createSpeechRecognizer(context.applicationContext) }.getOrNull()
            if (sr == null) {
                listening = false
                onFailure(context.getString(R.string.voice_device_unsupported))
                return@runOnMain
            }
            engine = sr
            sr.setRecognitionListener(
                DirectSpeechCallbacks(
                    onRms = { rms -> onLevel(((rms + 2f) / 12f).coerceIn(0f, 1f)) },
                    onPartial = { txt -> if (txt.isNotBlank()) lastPartial = txt },
                    onFinal = { txt ->
                        listening = false
                        val best = txt.ifBlank { lastPartial }.trim()
                        releaseEngine()
                        if (best.isEmpty()) onFailure(context.getString(R.string.voice_no_speech))
                        else onTranscript(best)
                    },
                    onErrorCode = { code ->
                        listening = false
                        val fallback = lastPartial.trim()
                        releaseEngine()
                        if (fallback.isNotEmpty() && (code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || code == SpeechRecognizer.ERROR_NO_MATCH)) {
                            onTranscript(fallback)
                        } else if (code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                            onFailure(context.getString(R.string.voice_no_speech))
                        } else {
                            onFailure(context.getString(R.string.voice_failed, localizedErrorReason(context, code)))
                        }
                    },
                ),
            )
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            }
            runCatching { sr.startListening(intent) }.onFailure { err ->
                listening = false
                releaseEngine()
                onFailure(context.getString(R.string.voice_failed, err.message ?: err.javaClass.simpleName))
            }
        }
        return true
    }

    fun finishListening() {
        if (!listening) return
        runOnMain { runCatching { engine?.stopListening() } }
    }

    fun abort() {
        listening = false
        lastPartial = ""
        runOnMain { releaseEngine() }
    }

    private fun releaseEngine() {
        val current = engine ?: return
        engine = null
        runCatching { current.cancel() }
        runCatching { current.destroy() }
    }

    companion object {
        fun isAvailable(context: Context): Boolean =
            runCatching { SpeechRecognizer.isRecognitionAvailable(context.applicationContext) }.getOrDefault(false)

        internal fun localizedErrorReason(context: Context, code: Int): String = when (code) {
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                context.getString(R.string.voice_stt_err_network)
            SpeechRecognizer.ERROR_AUDIO ->
                context.getString(R.string.voice_stt_err_audio)
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                context.getString(R.string.voice_stt_err_permissions)
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                context.getString(R.string.voice_stt_err_busy)
            SpeechRecognizer.ERROR_SERVER ->
                context.getString(R.string.voice_stt_err_server)
            SpeechRecognizer.ERROR_CLIENT ->
                context.getString(R.string.voice_stt_err_client)
            else ->
                context.getString(R.string.voice_stt_err_code, code)
        }
    }
}

private class DirectSpeechCallbacks(
    private val onRms: (Float) -> Unit,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onErrorCode: (Int) -> Unit,
) : RecognitionListener {
    override fun onResults(results: Bundle?) {
        val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
        onFinal(best)
    }

    override fun onPartialResults(partialResults: Bundle?) {
        val part = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
        onPartial(part)
    }

    override fun onError(error: Int) = onErrorCode(error)
    override fun onRmsChanged(rmsdB: Float) = onRms(rmsdB)
    override fun onReadyForSpeech(params: Bundle?) = Unit
    override fun onBeginningOfSpeech() = Unit
    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEndOfSpeech() = Unit
    override fun onEvent(eventType: Int, params: Bundle?) = Unit
}
