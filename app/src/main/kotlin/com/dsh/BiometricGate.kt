package com.dsh

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshLogoWordmark
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTopBar2
import com.dsh.core.designsystem.dshHideBehindOverlay
import com.dsh.feature.settings.logic.DshUserPrefs

/**
 * «Вход по отпечатку» из «Настройки → Безопасность»: при запуске и после минуты в фоне
 * DSH закрыт экраном блокировки, пока система не подтвердит отпечаток (или код телефона).
 */
object BiometricLock {
    private const val GRACE_MS = 60_000L

    /**
     * Есть ли на телефоне чем подтвердить вход (API 26+). Без отпечатка и без кода телефона
     * блокировка не включается и не закрывает DSH — иначе из приложения не выйти.
     */
    fun available(context: android.content.Context): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> availableApi30(context)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> availableApi29(context)
        else -> isDeviceSecure(context)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private fun availableApi30(context: android.content.Context): Boolean {
        val authenticators =
            android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val manager = context.getSystemService(android.hardware.biometrics.BiometricManager::class.java) ?: return false
        return runCatching { manager.canAuthenticate(authenticators) }.getOrNull() ==
            android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    @Suppress("DEPRECATION")
    private fun availableApi29(context: android.content.Context): Boolean {
        if (isDeviceSecure(context)) return true
        val manager = context.getSystemService(android.hardware.biometrics.BiometricManager::class.java) ?: return false
        return runCatching { manager.canAuthenticate() }.getOrNull() ==
            android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS
    }

    internal fun isDeviceSecure(context: android.content.Context): Boolean {
        val keyguard = context.getSystemService(android.app.KeyguardManager::class.java) ?: return false
        return runCatching { keyguard.isDeviceSecure }.getOrDefault(false)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    internal fun prompt(context: android.content.Context, title: String, subtitle: String): android.hardware.biometrics.BiometricPrompt {
        val authenticators =
            android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
        return android.hardware.biometrics.BiometricPrompt.Builder(context)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(authenticators)
            .build()
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    @Suppress("DEPRECATION")
    internal fun promptApi29(context: android.content.Context, title: String, subtitle: String): android.hardware.biometrics.BiometricPrompt =
        android.hardware.biometrics.BiometricPrompt.Builder(context)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setDeviceCredentialAllowed(true)
            .build()

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
    internal fun promptApi28(
        context: android.content.Context,
        title: String,
        subtitle: String,
        negativeLabel: String,
        onNegative: () -> Unit,
    ): android.hardware.biometrics.BiometricPrompt =
        android.hardware.biometrics.BiometricPrompt.Builder(context)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButton(negativeLabel, context.mainExecutor) { _, _ -> onNegative() }
            .build()

    @Suppress("DEPRECATION")
    internal fun confirmCredentialIntent(
        context: android.content.Context,
        title: String,
        subtitle: String,
    ): android.content.Intent? {
        val keyguard = context.getSystemService(android.app.KeyguardManager::class.java) ?: return null
        return runCatching { keyguard.createConfirmDeviceCredentialIntent(title, subtitle) }.getOrNull()
    }

    private var _locked by mutableStateOf(true)
    var locked: Boolean
        get() = _locked
        set(value) {
            _locked = value
            pausedAt = 0L
        }

    var isAvailable by mutableStateOf(false)
        private set
    @Volatile
    private var pausedAt = 0L

    /** Монотонный источник времени (устойчив к переводу системных часов); переопределяется в тестах. */
    internal var clockMs: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    /**
     * Актуальное состояние блокировки с учётом таймаута фона [GRACE_MS], даже если
     * `onResume()` ещё не вызывался (например, для действий из шторки уведомлений).
     */
    fun isLockedNow(): Boolean {
        if (locked) return true
        val paused = pausedAt
        if (paused <= 0L) return false
        val elapsed = clockMs() - paused
        return elapsed < 0L || elapsed > GRACE_MS
    }

    fun refreshAvailability(context: android.content.Context): Boolean =
        available(context).also { isAvailable = it }

    fun unlock() {
        locked = false
    }

    fun clearPauseTimestamp() {
        pausedAt = 0L
    }

    fun onPause() { pausedAt = clockMs() }

    fun onResume() {
        val paused = pausedAt
        val elapsed = clockMs() - paused
        if (paused > 0L && (elapsed < 0L || elapsed > GRACE_MS)) {
            locked = true
        }
    }

    internal fun resetForTest() {
        _locked = true
        isAvailable = false
        pausedAt = 0L
        clockMs = { android.os.SystemClock.elapsedRealtime() }
        com.dsh.core.designsystem.ScreenLockState.locked = false
    }
}

/** Закрыт ли сейчас DSH экраном блокировки. */
@Composable
fun biometricGateActive(): Boolean {
    val context = LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val enabled = DshUserPrefs.biometric
    LaunchedEffect(enabled) {
        if (!enabled) BiometricLock.clearPauseTimestamp()
    }
    androidx.compose.runtime.DisposableEffect(lifecycle, context) {
        BiometricLock.refreshAvailability(context)
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                BiometricLock.refreshAvailability(context)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return enabled && BiometricLock.locked && BiometricLock.isAvailable
}

/**
 * Основной интерфейс под замком (G-07): у него нет семантики — TalkBack и службы специальных возможностей не читают
 * чат и не нажимают «Разрешить» в одобрении, — ввод с клавиатуры и «Назад» до него не доходят, фокус снят
 * (клавиатура закрывается), а модальные окна `Dialog(...)` подавлены через [com.dsh.core.designsystem.LocalScreenLocked].
 * Состояние экранов при этом сохраняется: после входа всё как было.
 */
@Composable
fun LockedContent(locked: Boolean, content: @Composable () -> Unit) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(locked) { if (locked) focus.clearFocus(force = true) }
    androidx.compose.runtime.DisposableEffect(locked) {
        com.dsh.core.designsystem.ScreenLockState.locked = locked
        onDispose { com.dsh.core.designsystem.ScreenLockState.locked = false }
    }
    androidx.compose.runtime.CompositionLocalProvider(
        com.dsh.core.designsystem.LocalScreenLocked provides locked,
    ) {
        Box(
            if (locked) {
                Modifier.fillMaxSize()
                    .dshHideBehindOverlay(true)
                    .onPreviewKeyEvent { true }
            } else Modifier.fillMaxSize(),
        ) { content() }
    }
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
private fun authenticateWithBiometricPrompt(
    context: android.content.Context,
    title: String,
    subtitle: String,
    cancelLabel: String,
    onSuccess: () -> Unit,
    onFinished: () -> Unit,
    onFallbackCredential: () -> Unit,
) {
    val prompt = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> BiometricLock.prompt(context, title, subtitle)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> BiometricLock.promptApi29(context, title, subtitle)
        else -> BiometricLock.promptApi28(
            context = context,
            title = title,
            subtitle = subtitle,
            negativeLabel = cancelLabel,
            onNegative = {
                onFinished()
                onFallbackCredential()
            },
        )
    }
    prompt.authenticate(
        android.os.CancellationSignal(),
        context.mainExecutor,
        object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?) {
                onFinished()
                onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                onFinished()
                if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P &&
                    (errorCode == android.hardware.biometrics.BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS ||
                        errorCode == android.hardware.biometrics.BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT ||
                        errorCode == android.hardware.biometrics.BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE)
                ) {
                    onFallbackCredential()
                }
            }
        },
    )
}

@Composable
fun BiometricGate(onBack: (() -> Unit)? = null) {
    if (!biometricGateActive()) return
    val context = LocalContext.current
    // «Назад» под замком не закрывает листы под ним — DSH уходит в фон, как с экрана блокировки
    // (или закрывает оверлей-активность, если передан [onBack]).
    androidx.activity.compose.BackHandler {
        if (onBack != null) onBack() else (context as? android.app.Activity)?.moveTaskToBack(true)
    }
    var asking by remember { mutableStateOf(false) }
    val title = stringResource(R.string.bio_title)
    val sub = stringResource(R.string.bio_sub)
    val cancelLabel = stringResource(R.string.action_cancel)
    val credentialLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        asking = false
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            BiometricLock.unlock()
        }
    }
    fun launchDeviceCredential() {
        val intent = BiometricLock.confirmCredentialIntent(context, title, sub) ?: return
        asking = true
        runCatching { credentialLauncher.launch(intent) }.onFailure { asking = false }
    }
    fun ask() {
        if (asking) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            asking = true
            runCatching {
                authenticateWithBiometricPrompt(
                    context = context,
                    title = title,
                    subtitle = sub,
                    cancelLabel = cancelLabel,
                    onSuccess = { BiometricLock.unlock() },
                    onFinished = { asking = false },
                    onFallbackCredential = { launchDeviceCredential() },
                )
            }.onFailure {
                asking = false
                launchDeviceCredential()
            }
        } else {
            // API 26–27: подтверждение через системный экран PIN / графического ключа / пароля.
            launchDeviceCredential()
        }
    }
    LaunchedEffect(Unit) { ask() }
    val c = Dsh.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        DshTopBar2(
            leading = { DshLogoWordmark() },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DshSpace.screenMargin, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        ) {
            DshCircleBadge(size = 52.dp, bg = c.blueSoft, ink = c.accent) {
                Icon(DshGlyphs.Fingerprint, contentDescription = null, modifier = Modifier.size(24.dp))
            }
            Text(title, style = Dsh.type.title, color = c.ink, textAlign = TextAlign.Center)
            Text(sub, style = Dsh.type.body, color = c.soft, textAlign = TextAlign.Center)
        }
        DshButton(
            text = stringResource(R.string.bio_unlock),
            onClick = { ask() },
            kind = DshButtonKind.Primary,
            icon = DshGlyphs.Fingerprint,
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = DshSpace.screenMargin, vertical = 16.dp),
        )
    }
}
