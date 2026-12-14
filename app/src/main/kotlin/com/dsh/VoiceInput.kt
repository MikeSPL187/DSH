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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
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
    private val activeChatKey: () -> String = { "${hostId()}|pending" },
    private val useDirectFallback: () -> Boolean = { false },
) {
    private val mainHandler by lazy { runCatching { Looper.getMainLooper()?.let(::Handler) }.getOrNull() }
    private val directRecognizer = DirectVoiceRecognizer(context)
    private val sessionGen = AtomicLong(0L)
    @Volatile
    private var transcribeJob: Job? = null
    @Volatile
    private var limitsJob: Job? = null
    @Volatile
    private var pendingDuplexStart = false
    @Volatile
    private var capturedHostId: String = hostId()
    @Volatile
    private var capturedChatKey: String = activeChatKey()

    internal var requestPermission: () -> Unit = {}

    /** Пользователь отказал навсегда («Больше не спрашивать»): системный запрос уже не появится. */
    internal var permanentlyDenied: () -> Boolean = { false }
    private var sendToSettings = false

    /** Актуальные лимиты провайдера из `SpeechCatalog` (`maxDurationSeconds` и `maxAudioBytes`) (DSH-136). */
    @Volatile
    internal var maxSeconds: Int = 120

    @Volatile
    internal var maxAudioBytes: Long = 4L * 1024 * 1024

    internal val isDuplexBackendAvailable: Boolean
        get() = !useDirectFallback()

    internal val duplexController: DuplexVoiceController = DuplexVoiceController(
        isTtsSpeaking = { speechReader.isSpeaking },
        onBargeInStopTts = { speechReader.stop() },
        onLevel = { level -> postMain { runtimeUi.voiceLevel = level } },
        onUtteranceReady = { wav ->
            val gen = sessionGen.get()
            val targetHost = capturedHostId
            val targetChat = capturedChatKey
            postMain { submitWavForTranscription(wav, gen, targetHost, targetChat, fromDuplex = true) }
        },
        onError = { postMain { onDuplexError() } },
    )

    init {
        speechReader.onSpeakingChanged = { speaking ->
            postMain { runtimeUi.voiceDuplexSpeaking = speaking }
        }
        recorder.onError = {
            postMain { onRecorderError() }
        }
        recorder.onMaxBytesReached = {
            postMain {
                if (runtimeUi.voiceRecording && !runtimeUi.voiceDuplexActive) {
                    stop()
                }
            }
        }
    }

    internal fun refreshLimits(targetHost: String = hostId()) {
        limitsJob?.cancel()
        limitsJob = scope.launch {
            val catalog = com.dsh.core.model.runSuspendCatching {
                repository.speech.speechCatalog(targetHost).getOrNull()
            }.getOrNull() ?: return@launch
            applyCatalogLimits(catalog.maxDurationSeconds, catalog.maxAudioBytes)
        }
    }

    internal fun applyCatalogLimits(catalogMaxSeconds: Int, catalogMaxAudioBytes: Long) {
        val limits = computeEffectiveVoiceLimits(catalogMaxSeconds, catalogMaxAudioBytes)
        maxSeconds = limits.maxSeconds
        maxAudioBytes = limits.maxAudioBytes
        recorder.maxPcmBytes = limits.effectivePcmBytes
        duplexController.maxUtterancePcmBytes = limits.effectivePcmBytes
    }

    private fun onRecorderError() {
        if (!runtimeUi.voiceRecording && !runtimeUi.voiceBusy) return
        val errGen = sessionGen.incrementAndGet()
        runtimeUi.voiceRecording = false
        runtimeUi.voiceBusy = false
        runtimeUi.voiceLevel = 0f
        runtimeUi.voiceError = context.getString(R.string.voice_device_unsupported)
        scope.launch(Dispatchers.IO) {
            // Не отменяем новую запись, если пользователь успел нажать start() до выполнения IO-очистки (C-27).
            if (sessionGen.get() == errGen) recorder.cancel()
        }
    }

    private fun onDuplexError() {
        if (!runtimeUi.voiceDuplexActive && !runtimeUi.voiceBusy) return
        sessionGen.incrementAndGet()
        transcribeJob?.cancel()
        transcribeJob = null
        speechReader.stop()
        runtimeUi.voiceDuplexActive = false
        runtimeUi.voiceDuplexSpeaking = false
        runtimeUi.duplexVoiceUtterance = null
        runtimeUi.voiceRecording = false
        runtimeUi.voiceBusy = false
        runtimeUi.voiceLevel = 0f
        runtimeUi.voiceError = context.getString(R.string.voice_device_unsupported)
    }

    private fun runCleanupOffMain(vararg tasks: (() -> Unit)?) {
        val nonNull = tasks.filterNotNull()
        if (nonNull.isEmpty()) return
        val runner = { nonNull.forEach { task -> runCatching(task) } }
        if (scope.isActive) {
            scope.launch(Dispatchers.IO + NonCancellable) { runner() }
        } else {
            Thread(runner, "dsh-voice-cleanup").apply {
                isDaemon = true
                start()
            }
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
        sessionGen.incrementAndGet()
        transcribeJob?.cancel()
        transcribeJob = null
        runCleanupOffMain(duplexController.detachForTeardown())
        speechReader.stop()
        runtimeUi.voiceDuplexActive = false
        runtimeUi.voiceDuplexSpeaking = false
        runtimeUi.duplexVoiceUtterance = null
        runtimeUi.voiceRecording = false
        runtimeUi.voiceBusy = false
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
        val startHost = hostId()
        val startChatKey = activeChatKey()
        capturedHostId = startHost
        capturedChatKey = startChatKey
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
                            transcribeJob?.cancel()
                            transcribeJob = null
                            runtimeUi.voiceRecording = false
                            runtimeUi.voiceBusy = false
                            runtimeUi.voiceLevel = 0f
                            // Привязка транскрипции к чату старта записи (DSH-137).
                            if (activeChatKey() == startChatKey) {
                                runtimeUi.voiceTranscriptTarget = startChatKey
                                runtimeUi.voiceTranscript = txt
                            }
                            runtimeUi.voiceError = null
                        }
                    }
                },
                onFailure = { err ->
                    postMain {
                        if (sessionGen.get() == gen) {
                            transcribeJob?.cancel()
                            transcribeJob = null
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
        val effectivePcm = computeEffectiveVoiceLimits(maxSeconds, maxAudioBytes).effectivePcmBytes
        recorder.maxPcmBytes = effectivePcm
        duplexController.maxUtterancePcmBytes = effectivePcm
        refreshLimits(startHost)
        runtimeUi.voiceRecording = recorder.start()
        if (!runtimeUi.voiceRecording) runtimeUi.voiceError = context.getString(R.string.voice_device_unsupported)
    }

    internal fun beginDuplex() {
        pendingDuplexStart = false
        if (useDirectFallback()) {
            runtimeUi.voiceDuplexActive = false
            runtimeUi.voiceRecording = false
            runtimeUi.voiceBusy = false
            runtimeUi.voiceError = context.getString(R.string.voice_service_unavailable)
            return
        }
        sessionGen.incrementAndGet()
        capturedHostId = hostId()
        capturedChatKey = activeChatKey()
        transcribeJob?.cancel()
        transcribeJob = null
        directRecognizer.abort()
        recorder.cancel()
        runtimeUi.voiceRecording = false
        runtimeUi.voiceBusy = false
        runtimeUi.voiceError = null
        runtimeUi.duplexVoiceUtterance = null
        runtimeUi.voiceSeconds = 0
        val effectivePcm = computeEffectiveVoiceLimits(maxSeconds, maxAudioBytes).effectivePcmBytes
        duplexController.maxUtterancePcmBytes = effectivePcm
        refreshLimits(capturedHostId)
        val started = duplexController.start()
        runtimeUi.voiceDuplexActive = started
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
            val gen = sessionGen.get()
            runtimeUi.voiceRecording = false
            runtimeUi.voiceLevel = 0f
            runtimeUi.voiceBusy = true
            directRecognizer.finishListening()
            transcribeJob?.cancel()
            transcribeJob = scope.launch {
                delay(DIRECT_STOP_WATCHDOG_MS)
                if (sessionGen.get() == gen && runtimeUi.voiceBusy) {
                    sessionGen.incrementAndGet()
                    directRecognizer.abort()
                    runtimeUi.voiceBusy = false
                    runtimeUi.voiceError = context.getString(R.string.voice_no_speech)
                }
            }
            return
        }
        if (!runtimeUi.voiceRecording || runtimeUi.voiceBusy) return
        val gen = sessionGen.incrementAndGet()
        val targetHost = capturedHostId
        val targetChat = capturedChatKey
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
                transcribe(wav, gen, targetHost, targetChat)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                if (sessionGen.get() == gen) {
                    runtimeUi.voiceBusy = false
                }
            }
        }
    }

    private fun submitWavForTranscription(
        wav: ByteArray,
        gen: Long,
        targetHost: String,
        targetChat: String,
        fromDuplex: Boolean = false,
    ) {
        if (sessionGen.get() != gen) return
        transcribeJob?.cancel()
        runtimeUi.voiceBusy = true
        transcribeJob = scope.launch {
            try {
                transcribe(wav, gen, targetHost, targetChat, fromDuplex = fromDuplex)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                if (sessionGen.get() == gen) {
                    runtimeUi.voiceBusy = false
                }
            }
        }
    }

    private suspend fun transcribe(
        wav: ByteArray,
        gen: Long,
        targetHost: String,
        targetChat: String,
        fromDuplex: Boolean = false,
    ) {
        val catalog = repository.speech.speechCatalog(targetHost).getOrNull()
        if (sessionGen.get() != gen) return
        val provider = catalog?.selected
        if (catalog == null || provider == null) {
            if (runtimeUi.voiceDuplexActive || duplexController.isActive) {
                stopDuplex()
            }
            runtimeUi.voiceError = context.getString(R.string.voice_service_unavailable)
            return
        }
        // Обновляем кешированные лимиты и проверяем размер WAV до отправки (DSH-136).
        applyCatalogLimits(catalog.maxDurationSeconds, catalog.maxAudioBytes)
        if (catalog.maxAudioBytes > 44L && wav.size.toLong() > catalog.maxAudioBytes) {
            runtimeUi.voiceError = context.getString(R.string.voice_audio_too_large)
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
        repository.speech.speechTranscribe(targetHost, provider.id, catalog.language, encoded).fold(
            onSuccess = { text ->
                if (sessionGen.get() != gen) return
                if (text.isBlank()) {
                    runtimeUi.voiceError = context.getString(R.string.voice_no_speech)
                } else {
                    // Не вставляем запоздавшую расшифровку в черновик другого чата/хоста (DSH-137).
                    if (activeChatKey() != targetChat) return
                    if (fromDuplex) {
                        if (runtimeUi.voiceDuplexActive) {
                            runtimeUi.duplexVoiceUtterance = text
                        }
                    } else {
                        runtimeUi.voiceTranscriptTarget = targetChat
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
        runCleanupOffMain(recorder.detachForCancel(), duplexController.detachForTeardown())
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
        limitsJob?.cancel()
        limitsJob = null
        recorder.onLevel = null
        recorder.onError = null
        recorder.onMaxBytesReached = null
        speechReader.onSpeakingChanged = null
        speechReader.shutdown()
    }

    private companion object {
        const val DIRECT_STOP_WATCHDOG_MS = 5_000L
    }
}

/** Голосовой ввод, привязанный к экрану: уровень громкости, дуплексный VAD, таймер записи и `ON_STOP` teardown микрофона/TTS. */
@Composable
internal fun rememberVoiceInput(
    runtimeUi: AppRuntimeUiState,
    repository: DshRepository,
    hostId: () -> String,
    scope: CoroutineScope,
    activeChatKey: () -> String = { "${hostId()}|pending" },
    useDirectFallback: () -> Boolean = { false },
): VoiceInput {
    val context = LocalContext.current
    val mainHandler = remember { runCatching { Looper.getMainLooper()?.let(::Handler) }.getOrNull() }
    val voice = remember {
        VoiceInput(
            context = context,
            runtimeUi = runtimeUi,
            repository = repository,
            hostId = hostId,
            scope = scope,
            recorder = VoiceRecorder(),
            activeChatKey = activeChatKey,
            useDirectFallback = useDirectFallback,
        )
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

/** Рассчитанные эффективные лимиты голосовой записи из `SpeechCatalog` (DSH-136). */
internal data class EffectiveVoiceLimits(
    val maxSeconds: Int,
    val maxAudioBytes: Long,
    val effectivePcmBytes: Long,
)

/** Строгий минимум из байтового (`bytes - 44`) и временного (`secs * 32_000`) лимитов без завышения (DSH-136). */
internal fun computeEffectiveVoiceLimits(
    catalogMaxSeconds: Int,
    catalogMaxAudioBytes: Long,
): EffectiveVoiceLimits {
    val secs = catalogMaxSeconds.takeIf { it > 0 }?.coerceAtMost(600) ?: 120
    val bytes = catalogMaxAudioBytes.takeIf { it > 44L } ?: (4L * 1024 * 1024)
    val effectivePcm = minOf(bytes - 44L, secs.toLong() * 32_000L).coerceAtLeast(1L)
    return EffectiveVoiceLimits(secs, bytes, effectivePcm)
}
