package com.dsh

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.dsh.core.data.DshRepository
import com.dsh.voice.DuplexSpeechReader
import com.dsh.voice.DuplexVoiceController
import com.dsh.voice.VoiceRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * Голосовой ввод в поле чата: разрешение на микрофон, одноразовая запись ([VoiceRecorder]),
 * дуплексный режим с 20ms VAD и barge-in ([DuplexVoiceController] + [DuplexSpeechReader]),
 * и распознавание через речевой сервис Host.
 * Результат — [AppRuntimeUiState.voiceTranscript] (чат вставляет его в черновик),
 * ход и ошибки — в полях `voice*` того же состояния.
 */
class VoiceInput internal constructor(
    private val context: Context,
    private val runtimeUi: AppRuntimeUiState,
    private val repository: DshRepository,
    private val hostId: () -> String,
    private val scope: CoroutineScope,
    internal val recorder: VoiceRecorder,
    internal val speechReader: DuplexSpeechReader = DuplexSpeechReader(context),
    private val useDirectFallback: () -> Boolean = { false },
) {
    private val mainHandler by lazy { runCatching { Looper.getMainLooper()?.let(::Handler) }.getOrNull() }
    private val directRecognizer = DirectVoiceRecognizer(context)
    private val sessionGen = AtomicLong(0L)
    @Volatile
    private var transcribeJob: Job? = null
    @Volatile
    private var pendingDuplexStart = false

    internal var requestPermission: () -> Unit = {}

    /** Пользователь отказал навсегда («Больше не спрашивать»): системный запрос уже не появится. */
    internal var permanentlyDenied: () -> Boolean = { false }
    private var sendToSettings = false

    /** Запись не дольше, чем принимает Host (catalog.maxDurationSeconds). */
    internal val maxSeconds = 120

    internal val duplexController: DuplexVoiceController = DuplexVoiceController(
        isTtsSpeaking = { speechReader.isSpeaking },
        onBargeInStopTts = { speechReader.stop() },
        onLevel = { level -> postMain { runtimeUi.voiceLevel = level } },
        onUtteranceReady = { wav ->
            val gen = sessionGen.get()
            postMain { submitWavForTranscription(wav, gen, fromDuplex = true) }
        },
    )

    init {
        speechReader.onSpeakingChanged = { speaking ->
            postMain { runtimeUi.voiceDuplexSpeaking = speaking }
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

    fun start() {
        pendingDuplexStart = false
        requestOrRun { begin() }
    }

    /** Включить дуплексный голосовой режим с автоматическим barge-in и `ON_STOP` teardown. */
    fun startDuplex() {
        pendingDuplexStart = true
        requestOrRun { beginDuplex() }
    }

    fun stopDuplex() {
        pendingDuplexStart = false
        duplexController.teardown()
        runtimeUi.voiceDuplexActive = false
        runtimeUi.voiceDuplexSpeaking = false
        runtimeUi.duplexVoiceUtterance = null
        runtimeUi.voiceRecording = false
        runtimeUi.voiceLevel = 0f
    }

    fun speakDuplex(text: String) {
        speechReader.speak(text)
    }

    private fun requestOrRun(onGranted: () -> Unit) {
        val granted = context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        when {
            granted -> onGranted()
            // Запрос больше не показывается (G-35) — открыть настройки приложения, где микрофон включается.
            sendToSettings -> runCatching {
                context.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + context.packageName))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            else -> requestPermission()
        }
    }

    internal fun onPermissionResult(granted: Boolean) {
        if (granted) {
            if (pendingDuplexStart) beginDuplex() else begin()
        } else {
            pendingDuplexStart = false
            denied()
        }
    }

    internal fun begin() {
        pendingDuplexStart = false
        val gen = sessionGen.incrementAndGet()
        transcribeJob?.cancel()
        transcribeJob = null
        if (duplexController.isActive) {
            duplexController.teardown()
            runtimeUi.voiceDuplexActive = false
            runtimeUi.voiceDuplexSpeaking = false
        }
        directRecognizer.abort()
        speechReader.stop()
        runtimeUi.voiceBusy = false
        runtimeUi.voiceError = null
        runtimeUi.voiceSeconds = 0
        if (useDirectFallback() && DirectVoiceRecognizer.isAvailable(context)) {
            val started = directRecognizer.startListening(
                onLevel = { lvl -> postMain { if (sessionGen.get() == gen) runtimeUi.voiceLevel = lvl } },
                onTranscript = { txt ->
                    postMain {
                        if (sessionGen.get() == gen) {
                            runtimeUi.voiceRecording = false
                            runtimeUi.voiceBusy = false
                            runtimeUi.voiceLevel = 0f
                            runtimeUi.voiceTranscript = txt
                            runtimeUi.voiceError = null
                        }
                    }
                },
                onFailure = { err ->
                    postMain {
                        if (sessionGen.get() == gen) {
                            runtimeUi.voiceRecording = false
                            runtimeUi.voiceBusy = false
                            runtimeUi.voiceLevel = 0f
                            runtimeUi.voiceError = err
                        }
                    }
                },
            )
            runtimeUi.voiceRecording = started
            if (!started) runtimeUi.voiceError = context.getString(R.string.voice_device_unsupported)
            return
        }
        runtimeUi.voiceRecording = recorder.start()
        if (!runtimeUi.voiceRecording) runtimeUi.voiceError = context.getString(R.string.voice_device_unsupported)
    }

    internal fun beginDuplex() {
        pendingDuplexStart = false
        sessionGen.incrementAndGet()
        transcribeJob?.cancel()
        transcribeJob = null
        recorder.cancel()
        runtimeUi.voiceBusy = false
        runtimeUi.voiceError = null
        runtimeUi.duplexVoiceUtterance = null
        runtimeUi.voiceSeconds = 0
        val started = duplexController.start()
        runtimeUi.voiceDuplexActive = started
        runtimeUi.voiceRecording = started
        if (!started) runtimeUi.voiceError = context.getString(R.string.voice_device_unsupported)
    }

    internal fun denied() {
        sendToSettings = permanentlyDenied()
        runtimeUi.voiceError = context.getString(if (sendToSettings) R.string.voice_permission_settings else R.string.voice_permission_denied)
    }

    fun stop() {
        if (duplexController.isActive || runtimeUi.voiceDuplexActive) {
            stopDuplex()
            return
        }
        if (directRecognizer.isActive) {
            runtimeUi.voiceRecording = false
            runtimeUi.voiceLevel = 0f
            runtimeUi.voiceBusy = true
            directRecognizer.finishListening()
            return
        }
        if (!runtimeUi.voiceRecording || runtimeUi.voiceBusy) return
        val gen = sessionGen.incrementAndGet()
        runtimeUi.voiceRecording = false
        runtimeUi.voiceLevel = 0f
        runtimeUi.voiceBusy = true
        transcribeJob?.cancel()
        transcribeJob = scope.launch {
            try {
                val wav = withContext(Dispatchers.IO) { recorder.stop() }
                if (sessionGen.get() != gen) return@launch
                if (wav == null) {
                    runtimeUi.voiceError = context.getString(R.string.voice_no_speech)
                    return@launch
                }
                transcribe(wav, gen)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                if (sessionGen.get() == gen) {
                    runtimeUi.voiceBusy = false
                }
            }
        }
    }

    private fun submitWavForTranscription(wav: ByteArray, gen: Long, fromDuplex: Boolean = false) {
        if (sessionGen.get() != gen) return
        transcribeJob?.cancel()
        runtimeUi.voiceBusy = true
        transcribeJob = scope.launch {
            try {
                transcribe(wav, gen, fromDuplex = fromDuplex)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                if (sessionGen.get() == gen) {
                    runtimeUi.voiceBusy = false
                }
            }
        }
    }

    private suspend fun transcribe(wav: ByteArray, gen: Long, fromDuplex: Boolean = false) {
        val host = hostId()
        val catalog = repository.speech.speechCatalog(host).getOrNull()
        if (sessionGen.get() != gen) return
        val provider = catalog?.selected
        if (catalog == null || provider == null) {
            if (runtimeUi.voiceDuplexActive || duplexController.isActive) {
                stopDuplex()
            }
            runtimeUi.voiceError = context.getString(R.string.voice_service_unavailable)
            return
        }
        // Распознаватель не готов — говорим об этом прямо, а не общим «не удалось распознать».
        val phase = provider.preparation?.phase
        if (phase != "ready" && phase != "standby") {
            if (runtimeUi.voiceDuplexActive || duplexController.isActive) {
                stopDuplex()
            }
            runtimeUi.voiceError = context.getString(R.string.voice_prepare_required)
            return
        }
        val encoded = withContext(Dispatchers.Default) {
            android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP)
        }
        if (sessionGen.get() != gen) return
        repository.speech.speechTranscribe(host, provider.id, catalog.language, encoded).fold(
            onSuccess = { text ->
                if (sessionGen.get() != gen) return
                if (text.isBlank()) {
                    runtimeUi.voiceError = context.getString(R.string.voice_no_speech)
                } else {
                    if (fromDuplex && runtimeUi.voiceDuplexActive) {
                        runtimeUi.duplexVoiceUtterance = text
                    } else {
                        runtimeUi.voiceTranscript = text
                    }
                    runtimeUi.voiceError = null
                }
            },
            onFailure = { error ->
                if (sessionGen.get() != gen) return
                runtimeUi.voiceError = context.getString(R.string.voice_failed, error.message ?: error.toString())
            },
        )
    }

    fun cancel() {
        pendingDuplexStart = false
        sessionGen.incrementAndGet()
        transcribeJob?.cancel()
        transcribeJob = null
        directRecognizer.abort()
        recorder.cancel()
        duplexController.teardown()
        speechReader.stop()
        runtimeUi.voiceRecording = false
        runtimeUi.voiceDuplexActive = false
        runtimeUi.voiceDuplexSpeaking = false
        runtimeUi.duplexVoiceUtterance = null
        runtimeUi.voiceBusy = false
        runtimeUi.voiceLevel = 0f
    }

    internal fun dispose() {
        cancel()
        recorder.onLevel = null
        speechReader.onSpeakingChanged = null
        speechReader.shutdown()
    }
}

/** Голосовой ввод, привязанный к экрану: уровень громкости, дуплексный VAD, таймер записи и `ON_STOP` teardown микрофона/TTS. */
@Composable
internal fun rememberVoiceInput(
    runtimeUi: AppRuntimeUiState,
    repository: DshRepository,
    hostId: () -> String,
    scope: CoroutineScope,
    useDirectFallback: () -> Boolean = { false },
): VoiceInput {
    val context = LocalContext.current
    val mainHandler = remember { runCatching { Looper.getMainLooper()?.let(::Handler) }.getOrNull() }
    val voice = remember {
        VoiceInput(context, runtimeUi, repository, hostId, scope, VoiceRecorder(), useDirectFallback = useDirectFallback)
    }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted -> voice.onPermissionResult(granted) }
    voice.requestPermission = { launcher.launch(android.Manifest.permission.RECORD_AUDIO) }
    val activity = androidx.activity.compose.LocalActivity.current
    voice.permanentlyDenied = { activity?.shouldShowRequestPermissionRationale(android.Manifest.permission.RECORD_AUDIO) == false }
    // Ушли в фон (`ON_STOP`) — жёстко останавливаем микрофон (recorder + duplexController) и TTS (G-35).
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, voice) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && (runtimeUi.voiceRecording || runtimeUi.voiceDuplexActive || voice.duplexController.isActive)) {
                voice.cancel()
            }
        }
        lifecycle.addObserver(voice.duplexController)
        lifecycle.addObserver(voice.speechReader)
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            lifecycle.removeObserver(voice.speechReader)
            lifecycle.removeObserver(voice.duplexController)
        }
    }
    DisposableEffect(voice) {
        voice.recorder.onLevel = { level ->
            if (mainHandler != null && Looper.myLooper() != Looper.getMainLooper()) {
                mainHandler.post { runtimeUi.voiceLevel = level }
            } else {
                runtimeUi.voiceLevel = level
            }
        }
        onDispose { voice.dispose() }
    }
    LaunchedEffect(runtimeUi.voiceRecording, runtimeUi.voiceDuplexActive) {
        while (runtimeUi.voiceRecording && !runtimeUi.voiceDuplexActive) {
            kotlinx.coroutines.delay(1_000)
            runtimeUi.voiceSeconds += 1
            if (runtimeUi.voiceSeconds >= voice.maxSeconds) {
                voice.stop()
                break
            }
        }
    }
    return voice
}
