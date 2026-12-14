package com.dsh

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import com.dsh.core.protocol.optString
import com.dsh.core.protocol.parseHostJson
import com.dsh.feature.runtime.KeyCheck
import com.dsh.feature.runtime.LinuxInstall
import com.dsh.feature.runtime.OnboardingKey
import com.dsh.feature.runtime.OnboardingKeyDraft
import com.dsh.feature.runtime.OnboardingProvider
import com.dsh.feature.runtime.OnboardingScreen
import com.dsh.runtime.host.HostRuntimeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Первый запуск: экран из прототипа поверх настоящей логики.
 *
 * Linux ставится в фоне с первой секунды (эффект установки в [MainAppHost] работает
 * независимо от экрана). Host стартует после выбора папки на шаге 2. «Начать работу»
 * доступна, когда Host отвечает; тогда же ключ записывается в Host.
 */
@Composable
internal fun FirstRunOnboarding(
    runtimeUi: AppRuntimeUiState,
    ui: AppUiState,
    scope: CoroutineScope,
    dshRepository: com.dsh.core.data.DshRepository,
    runtimeManager: HostRuntimeManager,
    activeWorkspace: java.io.File,
    modelProviders: ModelProviders,
    onboardingPreferences: com.dsh.feature.runtime.OnboardingPreferences,
    settingsRepository: com.dsh.core.data.DefaultSettingsRepository,
    oauthManager: com.dsh.core.protocol.DeepSeekOAuthManager,
    openAllFilesSettings: () -> Unit,
    onWorkspaceChosen: () -> Unit,
    backup: com.dsh.runtime.host.RuntimeBackupAndDiagnostics? = null,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var notify by rememberSaveable { mutableStateOf(true) }
    var finishing by remember { mutableStateOf(false) }

    val install = rememberFriendlyLinuxInstall(runtimeUi)

    // «Сообщить о готовности»: одно уведомление, если в этот момент приложение свёрнуто.
    LaunchedEffect(install.done) {
        if (install.done && notify && !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            DshNotifications.notify(
                context,
                context.getString(com.dsh.feature.runtime.R.string.ob_notify_title),
                context.getString(com.dsh.feature.runtime.R.string.ob_notify_text),
            )
        }
    }

    var language by remember {
        mutableStateOf(java.util.Locale.getDefault().language.takeIf { it in setOf("ru", "en") } ?: "en")
    }
    var usesPrivateWorkspace by remember { mutableStateOf(false) }
    var sharedGranted by remember { mutableStateOf(StorageAccess.sharedAccessGranted(context)) }
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                sharedGranted = StorageAccess.sharedAccessGranted(context)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(ui.hasAllFilesAccess) {
        sharedGranted = StorageAccess.sharedAccessGranted(context)
    }
    LaunchedEffect(Unit) {
        val (savedLang, isPrivate) = withContext(Dispatchers.IO) {
            val lang = AppLanguage.selection(context).takeIf { it != "system" }
                ?: java.util.Locale.getDefault().language.takeIf { it in setOf("ru", "en") }
                ?: "en"
            lang to StorageAccess.usesPrivateWorkspace(context)
        }
        language = savedLang
        usesPrivateWorkspace = isPrivate
    }

    // «Восстановить из резервной копии»: та же копия, что делают Настройки (без ключей).
    val toast = com.dsh.core.designsystem.kit.rememberToast()
    var restoring by remember { mutableStateOf(false) }
    // Восстановление в два шага (G-05): распаковать и показать, что заменится (и чья копия), затем перенести.
    var restorePlan by remember { mutableStateOf<com.dsh.runtime.host.RestorePlan?>(null) }
    val restoreLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null || backup == null || restoring) return@rememberLauncherForActivityResult
        restoring = true
        scope.launch {
            withContext(Dispatchers.IO) {
                com.dsh.core.model.runSuspendCatching { context.contentResolver.openInputStream(uri)!!.use { backup.prepareRestore(it).getOrThrow() } }
            }.onSuccess { restorePlan = it }.onFailure { toast.show(context.getString(R.string.ob_restore_failed)) }
            restoring = false
        }
    }
    val plan = restorePlan
    if (plan != null && backup != null) {
        RestoreConfirmDialog(
            plan = plan,
            onCancel = {
                restorePlan = null
                discardRestoreAsync(context, scope, backup, plan)
            },
            onConfirm = {
                if (restoring) return@RestoreConfirmDialog
                restorePlan = null
                restoring = true
                val appScope = (context.applicationContext as? DshApplication)?.applicationScope ?: scope
                appScope.launch(Dispatchers.Main.immediate) {
                    try {
                        val outcome = applyBackupRestoreSafely(runtimeManager, backup, activeWorkspace, plan)
                        val msg = when {
                            outcome.stopFailed -> context.getString(R.string.settings_restore_stop_failed)
                            outcome.restoredFiles == null && outcome.restartFailed ->
                                context.getString(R.string.settings_restore_apply_and_restart_failed)
                            outcome.restoredFiles == null -> context.getString(R.string.settings_restore_apply_failed)
                            outcome.restartFailed -> context.getString(R.string.settings_restore_restart_failed, outcome.restoredFiles)
                            else -> context.getString(R.string.ob_restore_done, outcome.restoredFiles)
                        }
                        toast.show(msg)
                    } finally {
                        restoring = false
                    }
                }
            },
        )
    }

    fun finishOnboarding(key: OnboardingKey?, skipLinux: Boolean) {
        if (finishing) return
        finishing = true
        scope.launch {
            try {
                val trimmedKey = key?.let { it.copy(key = it.key.trim(), baseUrl = it.baseUrl.trim()) }
                val isOllama = trimmedKey?.provider == OnboardingProvider.CUSTOM &&
                    com.dsh.feature.runtime.isLocalOllamaBaseUrl(trimmedKey.baseUrl)
                if (trimmedKey == null || (trimmedKey.key.isEmpty() && !isOllama)) {
                    OnboardingKeyDraft.clear()
                } else {
                    val canUseHost = !skipLinux &&
                        ui.activeHostId == com.dsh.core.model.HostDescriptor.Local().id &&
                        runtimeUi.localHostBound
                    if (canUseHost) {
                        applyKey(trimmedKey, ui.activeHostId, modelProviders, dshRepository, oauthManager, context)
                    } else {
                        applyKeyDirectOnly(trimmedKey, oauthManager)
                    }
                    OnboardingKeyDraft.clear()
                }
                runtimeUi.forceRootfsInstall = false
                runtimeUi.requiresLinuxForOnboarding = false
                onboardingPreferences.markCompleted()
                ui.chatMode = if (skipLinux) com.dsh.core.model.ChatMode.DIRECT else com.dsh.core.model.ChatMode.AGENT
                ui.escalatedToAgent = !skipLinux
                // Первый запуск включает вид работы с кодом только при выборе Linux Агента.
                val updated = ui.currentAppSettings.copy(showCodingView = !skipLinux, transcriptView = "standard")
                ui.currentAppSettings = updated
                settingsRepository.updateSettings { updated }
                runtimeUi.showOnboarding = false
            } finally {
                finishing = false
            }
        }
    }

    androidx.compose.foundation.layout.Box {
    OnboardingScreen(
        onRestoreBackup = if (backup != null) ({ restoreLauncher.launch(arrayOf("application/zip", "application/octet-stream")) }) else null,
        install = install,
        sharedAccessGranted = sharedGranted,
        checkKey = { provider, baseUrl, key -> checkApiKey(provider, baseUrl, key) },
        onWhereKey = {
            runCatching {
                context.startActivity(
                    android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://platform.deepseek.com/api_keys"))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        },
        onChoosePrivate = {
            scope.launch {
                if (!usesPrivateWorkspace) {
                    withContext(Dispatchers.IO) {
                        StorageAccess.choosePrivateWorkspace(context)
                    }
                    usesPrivateWorkspace = true
                    onWorkspaceChosen()
                }
                ui.hasAllFilesAccess = true
            }
        },
        onChooseShared = {
            if (usesPrivateWorkspace) {
                scope.launch {
                    withContext(Dispatchers.IO) {
                        StorageAccess.chooseSharedWorkspace(context)
                    }
                    usesPrivateWorkspace = false
                    onWorkspaceChosen()
                    sharedGranted = StorageAccess.sharedAccessGranted(context)
                    ui.hasAllFilesAccess = StorageAccess.hasAccess(context)
                }
            }
        },
        onRequestShared = openAllFilesSettings,
        onRetryInstall = {
            if (runtimeUi.rootfsSetupError != null) {
                runtimeUi.rootfsInstallAttempt++
            } else {
                runtimeUi.hostStartupError = false
                runtimeUi.hostStartupDetail = null
                runtimeUi.hostRetryKey += 1
                scope.launch {
                    withContext(Dispatchers.IO) { com.dsh.core.model.runSuspendCatching { runtimeManager.start(activeWorkspace.absolutePath) } }
                }
            }
        },
        onCopyReport = if (install.hostFailed) {
            {
                scope.launch {
                    val status = runtimeManager.getStatus()
                    copyHostStartupReport(context, status, status.lastError ?: runtimeUi.hostStartupDetail)
                }
            }
        } else null,
        notify = notify,
        onNotifyChange = { notify = it },
        language = language,
        onLanguage = { tag -> AppLanguage.apply(context, tag) },
        onFinish = { key ->
            finishOnboarding(key, skipLinux = !runtimeUi.localHostBound && !runtimeUi.requiresLinuxForOnboarding)
        },
        onSkipLinux = { key ->
            finishOnboarding(key, skipLinux = true)
        },
        onEnterLinuxStep = {
            runtimeUi.requiresLinuxForOnboarding = true
            ui.chatMode = com.dsh.core.model.ChatMode.AGENT
        },
    )
    com.dsh.core.designsystem.kit.ToastHost(toast)
    }
}

/** Ход установки с понятной причиной ошибки и технической подробностью. */
@Composable
internal fun rememberFriendlyLinuxInstall(runtimeUi: AppRuntimeUiState): LinuxInstall {
    val context = LocalContext.current
    val s = rememberLinuxInstall(runtimeUi)
    return friendlyLinuxInstall(s) { context.getString(it) }
}

internal fun friendlyLinuxInstall(s: LinuxInstall, getString: (Int) -> String): LinuxInstall {
    val raw = s.error ?: return s
    val message = if (s.hostFailed) com.dsh.feature.runtime.R.string.ob_err_host else installErrorText(raw)
    return s.copy(error = getString(message), errorDetail = raw)
}

/** Понятная причина сбоя установки по тексту исключения. */
private fun installErrorText(raw: String): Int {
    val t = raw.lowercase()
    return when {
        "cert" in t || "ssl" in t || "tls" in t || "handshake" in t -> com.dsh.feature.runtime.R.string.ob_err_tls
        "unknownhost" in t || "unable to resolve" in t || "timeout" in t || "timed out" in t ||
            "network" in t || "connect" in t || "offline" in t || "нет сети" in t -> com.dsh.feature.runtime.R.string.ob_err_offline
        "enospc" in t || "no space" in t || "space left" in t -> com.dsh.feature.runtime.R.string.ob_err_space
        else -> com.dsh.feature.runtime.R.string.ob_err_generic
    }
}

/**
 * Ход установки для шага 3 из настоящего прогресса rootfs и запуска Host.
 *
 * Установщик сообщает: загрузка 2–50 %, проверка SHA-256 52 %, распаковка 55–85 %,
 * донастройка до 100 %. На экране: «Загрузка», «Распаковка» (вместе с донастройкой)
 * и «Проверка» — запуск Host и ответ на первый запрос.
 */
@Composable
private fun rememberLinuxInstall(runtimeUi: AppRuntimeUiState): LinuxInstall {
    val context = LocalContext.current
    val (p, _) = runtimeUi.rootfsSetupProgress
    val rootfsDone = runtimeUi.rootfsReady == true
    val hostDone = runtimeUi.hostProgressReady
    val rootfs = if (rootfsDone) 1f else p.coerceIn(0f, 1f)
    val progress = if (hostDone && rootfsDone) 1f else rootfs * 0.92f
    val stage = when {
        rootfsDone -> 2
        rootfs < 0.51f -> 0
        else -> 1
    }
    val hostFailed = runtimeUi.rootfsSetupError == null && rootfsDone && runtimeUi.hostStartupError
    val error = runtimeUi.rootfsSetupError ?: if (hostFailed) {
        runtimeUi.hostStartupDetail ?: context.getString(R.string.host_startup_no_detail)
    } else null

    // Оставшееся время — по скорости ТЕКУЩЕГО этапа: загрузка бывает мгновенной (файл уже на телефоне
    // или быстрая сеть), а распаковка — долгой; средняя скорость с начала установки обещала «≈ 5 с»
    // на десятки минут. Пересчёт раз в секунду: если процент стоит, оценка честно растёт.
    var stageStart by remember { mutableStateOf(-1 to 0L) }
    var stageStartProgress by remember { mutableStateOf(0f) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(stage) {
        stageStart = stage to System.currentTimeMillis()
        stageStartProgress = progress
    }
    val installDone = rootfsDone && hostDone
    LaunchedEffect(installDone, error) {
        while (!installDone && error == null) {
            kotlinx.coroutines.delay(1000)
            now = System.currentTimeMillis()
        }
    }
    val eta = if (stageStart.first == stage) installEta(stageStart.second, stageStartProgress, now, progress) else null

    return LinuxInstall(
        progress = progress,
        stage = stage,
        downloadPercent = (((rootfs - 0.02f) / 0.48f) * 100).toInt().coerceIn(0, 100),
        unpackPercent = (((rootfs - 0.52f) / 0.48f) * 100).toInt().coerceIn(0, 100),
        etaSeconds = eta,
        done = rootfsDone && hostDone,
        error = error,
        hostFailed = hostFailed,
    )
}

/**
 * Сколько секунд осталось до конца установки по скорости текущего этапа; null — пока рано судить
 * (этап идёт меньше 5 с или продвинулся меньше чем на 1 %) или установка почти закончена.
 */
internal fun installEta(stageStartMs: Long, stageStartProgress: Float, nowMs: Long, progress: Float): Int? {
    if (progress !in 0.02f..0.99f) return null
    val elapsed = (nowMs - stageStartMs) / 1000f
    val done = progress - stageStartProgress
    if (elapsed < 5f || done < 0.01f) return null
    return ((1f - progress) / (done / elapsed)).toInt()
}

internal val keyClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .dns(com.dsh.core.protocol.SafePublicDns(allowLoopback = false))
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
}

private val ollamaKeyClient: OkHttpClient by lazy {
    keyClient.newBuilder()
        .dns(com.dsh.core.protocol.SafePublicDns(allowLoopback = true))
        .build()
}

/**
 * Проверка ключа прямо у провайдера, до запуска Host.
 * DeepSeek — `GET /user/balance` (заодно остаток), свой API — `GET {base}/models`,
 * локальная Ollama на loopback — `GET {base}/v1/models` или `/api/tags`.
 * Ключ никуда не сохраняется и не логируется.
 */
internal suspend fun checkApiKey(provider: OnboardingProvider, baseUrl: String, key: String): KeyCheck =
    withContext(Dispatchers.IO) {
        val cleanKey = key.trim()
        val trimmedBase = baseUrl.trim().trimEnd('/')
        val allowLan = com.dsh.feature.settings.logic.DshUserPrefs.allowLanLocalModels
        val isLocalOrLan = provider == OnboardingProvider.CUSTOM &&
            com.dsh.feature.runtime.isLocalOrLanModelBaseUrl(trimmedBase, allowLan = allowLan)
        val parsedHost = runCatching { java.net.URI(trimmedBase).host?.lowercase().orEmpty() }.getOrDefault("")
        val isAnthropic = provider == OnboardingProvider.CUSTOM && (parsedHost == "api.anthropic.com" || parsedHost.endsWith(".anthropic.com"))
        val isGemini = provider == OnboardingProvider.CUSTOM && parsedHost == "generativelanguage.googleapis.com"
        if (cleanKey.isEmpty() && !isLocalOrLan) return@withContext KeyCheck.Bad
        if (cleanKey.isNotEmpty() && com.dsh.feature.settings.logic.ProviderCatalog.isSubscriptionToken(cleanKey)) {
            return@withContext KeyCheck.Subscription
        }
        val url = when (provider) {
            OnboardingProvider.DEEPSEEK -> "https://api.deepseek.com/user/balance"
            OnboardingProvider.CUSTOM -> when {
                isLocalOrLan && !trimmedBase.endsWith("/v1") && !trimmedBase.endsWith("/models") -> "$trimmedBase/v1/models"
                isAnthropic && !trimmedBase.endsWith("/v1") && !trimmedBase.endsWith("/models") -> "$trimmedBase/v1/models"
                isGemini && !trimmedBase.contains("/v1beta") && !trimmedBase.endsWith("/models") -> "$trimmedBase/v1beta/models"
                trimmedBase.endsWith("/models") -> trimmedBase
                else -> "$trimmedBase/models"
            }
        }
        val validatedUrl = if (isLocalOrLan) {
            com.dsh.core.model.PublicNetGuard.validateLanOrRemoteHttpUrl(
                url = url,
                allowLoopback = true,
                allowLan = allowLan,
            )?.takeIf { com.dsh.feature.runtime.isLocalOrLanModelBaseUrl(it, allowLan = allowLan) }
                ?: return@withContext KeyCheck.Bad
        } else {
            com.dsh.core.model.PublicNetGuard.validateRemoteHttpUrl(url, allowLoopback = false)
                ?: return@withContext KeyCheck.Bad
        }
        val isHttp = validatedUrl.startsWith("http://", ignoreCase = true)
        try {
            com.dsh.core.protocol.LanCleartextBridge.withLanHttpRelayIfNeeded(
                url = validatedUrl,
                allowLan = isLocalOrLan && allowLan,
                dns = keyClient.dns,
            ) { relay ->
                val reqBuilder = Request.Builder().get()
                relay.applyTo(reqBuilder)
                if (cleanKey.isNotEmpty() && !(isLocalOrLan && (cleanKey == "ollama" || cleanKey == "lm-studio"))) {
                    when {
                        isAnthropic -> {
                            reqBuilder.header("x-api-key", cleanKey)
                            reqBuilder.header("anthropic-version", "2023-06-01")
                        }
                        isGemini -> reqBuilder.header("x-goog-api-key", cleanKey)
                        else -> reqBuilder.header("Authorization", "Bearer $cleanKey")
                    }
                }
                val request = runCatching { reqBuilder.build() }.getOrNull() ?: return@withContext KeyCheck.Bad
                val client = if (isLocalOrLan) {
                    com.dsh.core.protocol.LanCleartextBridge.configureClientBuilder(
                        baseClient = keyClient,
                        relay = relay,
                        allowLoopback = true,
                        allowLan = allowLan,
                        isHttp = isHttp,
                    ).build()
                } else {
                    keyClient
                }
                client.newCall(request).execute().use { response ->
                    when {
                        response.code == 401 || response.code == 403 -> KeyCheck.Bad
                        response.code == 404 && isLocalOrLan -> checkOllamaTagsFallback(trimmedBase, allowLan = allowLan)
                        !response.isSuccessful -> if (response.code >= 500) KeyCheck.Offline else KeyCheck.Bad
                        else -> {
                            val body = readBoundedResponseText(response.body, MAX_KEY_CHECK_BODY_BYTES)
                                ?: return@withContext KeyCheck.Ok()
                            when (provider) {
                                OnboardingProvider.DEEPSEEK -> KeyCheck.Ok(balance = parseBalance(body))
                                OnboardingProvider.CUSTOM -> KeyCheck.Ok(
                                    models = if (isGemini) catalogModels("google", body) else parseModels(body),
                                )
                            }
                        }
                    }
                }
            }
        } catch (e: java.io.IOException) {
            KeyCheck.Offline
        }
    }

private fun checkOllamaTagsFallback(baseUrl: String, allowLan: Boolean = false): KeyCheck {
    val root = baseUrl.removeSuffix("/v1").trimEnd('/')
    val safeRoot = com.dsh.core.model.PublicNetGuard.validateLanOrRemoteHttpUrl(
        url = "$root/api/tags",
        allowLoopback = true,
        allowLan = allowLan,
    )?.takeIf { com.dsh.feature.runtime.isLocalOrLanModelBaseUrl(it, allowLan = allowLan) }
        ?: return KeyCheck.Bad
    return try {
        com.dsh.core.protocol.LanCleartextBridge.withLanHttpRelayIfNeeded(
            url = safeRoot,
            allowLan = allowLan,
            dns = keyClient.dns,
        ) { relay ->
            val reqBuilder = Request.Builder().get()
            relay.applyTo(reqBuilder)
            val request = runCatching { reqBuilder.build() }.getOrNull() ?: return KeyCheck.Offline
            val client = com.dsh.core.protocol.LanCleartextBridge.configureClientBuilder(
                baseClient = keyClient,
                relay = relay,
                allowLoopback = true,
                allowLan = allowLan,
                isHttp = safeRoot.startsWith("http://", ignoreCase = true),
            ).build()
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return KeyCheck.Offline
                val body = readBoundedResponseText(resp.body, MAX_KEY_CHECK_BODY_BYTES) ?: return KeyCheck.Ok()
                val obj = runCatching { onboardingModelsJson.parseHostJson(body) as? kotlinx.serialization.json.JsonObject }.getOrNull()
                val models = (obj?.get("models") as? kotlinx.serialization.json.JsonArray)?.mapNotNull { el ->
                    (el as? kotlinx.serialization.json.JsonObject)?.optString("name")?.takeIf { it.isNotBlank() }
                }.orEmpty()
                KeyCheck.Ok(models = models)
            }
        }
    } catch (_: java.io.IOException) {
        KeyCheck.Offline
    }
}

/** `balance_infos[0]` → «12,40 $» / «85,00 ¥» в формате текущего языка. */
internal fun parseBalance(body: String): String? = com.dsh.core.model.parseDeepSeekBalance(body)?.formatted()

private val onboardingModelsJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

/** Список моделей OpenAI-совместимого `/models` через `parseHostJson` + `optString`. */
internal fun parseModels(body: String): List<String> = runCatching {
    val root = onboardingModelsJson.parseHostJson(body) as? kotlinx.serialization.json.JsonObject
        ?: return@runCatching emptyList()
    val data = root["data"] as? kotlinx.serialization.json.JsonArray ?: return@runCatching emptyList()
    data.mapNotNull { el ->
        (el as? kotlinx.serialization.json.JsonObject)?.optString("id")?.takeIf { it.isNotBlank() }
    }
}.getOrDefault(emptyList())

/** Записывает ключ в Host тем же путём, что «Настройки → Модели», и обновляет каталог моделей. */
private suspend fun applyKey(
    key: OnboardingKey,
    hostId: String,
    modelProviders: ModelProviders,
    dshRepository: com.dsh.core.data.DshRepository,
    oauthManager: com.dsh.core.protocol.DeepSeekOAuthManager,
    context: android.content.Context,
) {
    modelProviders.refresh(hostId)
    val officialNamespaces = dshRepository.plugins.officialSettingsNamespaces()
    val existing = modelProviders.list(officialNamespaces)
    val cleanBase = key.baseUrl.trim().trimEnd('/')
    val isOllama = key.provider == OnboardingProvider.CUSTOM && com.dsh.feature.runtime.isLocalOllamaBaseUrl(cleanBase)
    val parsedHost = runCatching { java.net.URI(cleanBase).host?.lowercase(java.util.Locale.ROOT).orEmpty() }.getOrDefault("")
    val knownId = when {
        key.provider == OnboardingProvider.DEEPSEEK -> "deepseek"
        isOllama -> "ollama-local"
        parsedHost == "api.deepseek.com" -> "deepseek"
        parsedHost == "api.anthropic.com" || parsedHost.endsWith(".anthropic.com") -> "anthropic"
        parsedHost == "generativelanguage.googleapis.com" -> "google"
        parsedHost == "api.openai.com" -> "openai"
        parsedHost == "openrouter.ai" || parsedHost.endsWith(".openrouter.ai") -> "openrouter"
        else -> null
    }
    val matchedCatalog = when (knownId) {
        "deepseek" -> modelProviders.deepSeek(officialNamespaces)
        "anthropic", "google", "openai", "openrouter" -> existing.firstOrNull { it.id == knownId }
        else -> null
    }
    val normalizedOllamaUrl = if (cleanBase.endsWith("/v1")) cleanBase else "$cleanBase/v1"
    val effectiveBaseUrl = when {
        key.provider == OnboardingProvider.DEEPSEEK -> ""
        isOllama -> normalizedOllamaUrl
        matchedCatalog != null -> ""
        else -> cleanBase
    }
    val effectiveKey = if (isOllama) key.key.ifBlank { "ollama" } else key.key
    val effectiveModels = if (matchedCatalog != null) emptyList() else key.models
    fun customProviderUi(id: String, name: String, keyRef: String, url: String) =
        com.dsh.feature.settings.ModelProviderUi(
            id = id,
            name = name,
            models = key.models,
            keyRef = keyRef,
            keyConfigured = false,
            settingsNs = "llm-pi-ai",
            settingsPath = listOf("providers", id),
            baseUrl = url,
            declared = false,
            configured = false,
        )
    val provider = when {
        matchedCatalog != null -> matchedCatalog
        key.provider == OnboardingProvider.DEEPSEEK -> null
        isOllama -> customProviderUi("ollama-local", "Ollama", "OLLAMA_API_KEY", normalizedOllamaUrl)
        knownId == "anthropic" -> customProviderUi("anthropic", "Anthropic", "ANTHROPIC_API_KEY", cleanBase)
        knownId == "google" -> customProviderUi("google", "Google Gemini", "GOOGLE_API_KEY", cleanBase)
        knownId == "openai" -> customProviderUi("openai", "OpenAI", "OPENAI_API_KEY", cleanBase)
        knownId == "openrouter" -> customProviderUi("openrouter", "OpenRouter", "OPENROUTER_API_KEY", cleanBase)
        else -> customProviderUi("custom-api", "Custom API", "CUSTOM_API_API_KEY", cleanBase)
    }
    if (provider == null) {
        android.widget.Toast.makeText(context, context.getString(R.string.onboarding_key_failed), android.widget.Toast.LENGTH_LONG).show()
        return
    }
    if (!modelProviders.save(hostId, provider, effectiveKey, effectiveBaseUrl, effectiveModels)) {
        android.widget.Toast.makeText(context, context.getString(R.string.onboarding_key_failed), android.widget.Toast.LENGTH_LONG).show()
        return
    }
    applyKeyDirectOnly(key, oauthManager)
}

/** Сохранение ключа/Ollama напрямую в Keystore/Prefs без ожидания запуска Linux Host (0 мс Direct Chat). */
internal fun applyKeyDirectOnly(
    key: OnboardingKey,
    oauthManager: com.dsh.core.protocol.DeepSeekOAuthManager,
) {
    when (key.provider) {
        OnboardingProvider.DEEPSEEK -> {
            if (com.dsh.feature.settings.logic.ProviderCatalog.isSubscriptionToken(key.key)) return
            com.dsh.feature.settings.logic.ApiKeyVault.save(DEEPSEEK_VAULT_REF, key.key)
            oauthManager.signInWithApiKey(key.key)
        }
        OnboardingProvider.CUSTOM -> {
            val cleanBase = key.baseUrl.trim().trimEnd('/')
            if (com.dsh.feature.runtime.isLocalOllamaBaseUrl(cleanBase)) {
                val normalized = if (cleanBase.endsWith("/v1")) cleanBase else "$cleanBase/v1"
                com.dsh.feature.settings.logic.DshUserPrefs.ollamaBaseUrl = normalized
                com.dsh.feature.settings.logic.DshUserPrefs.ollamaEnabled = true
                if (key.models.isNotEmpty()) {
                    com.dsh.feature.settings.logic.DshUserPrefs.ollamaModels = key.models.joinToString(",")
                }
                com.dsh.feature.settings.logic.ApiKeyVault.save("OLLAMA_API_KEY", key.key.ifBlank { "ollama" })
                return
            }
            if (key.key.isBlank() || com.dsh.feature.settings.logic.ProviderCatalog.isSubscriptionToken(key.key)) return
            val host = runCatching { java.net.URI(cleanBase).host?.lowercase(java.util.Locale.ROOT).orEmpty() }.getOrDefault("")
            val ref = when {
                host == "api.deepseek.com" -> DEEPSEEK_VAULT_REF
                host == "api.openai.com" -> "OPENAI_API_KEY"
                host == "api.anthropic.com" || host.endsWith(".anthropic.com") -> "ANTHROPIC_API_KEY"
                host == "generativelanguage.googleapis.com" -> "GOOGLE_API_KEY"
                host == "openrouter.ai" || host.endsWith(".openrouter.ai") -> "OPENROUTER_API_KEY"
                else -> {
                    com.dsh.feature.settings.logic.DshUserPrefs.customDirectBaseUrl = cleanBase
                    com.dsh.feature.settings.logic.DshUserPrefs.customDirectModels = key.models.joinToString(",")
                    "CUSTOM_API_API_KEY"
                }
            }
            com.dsh.feature.settings.logic.ApiKeyVault.save(ref, key.key)
            if (ref == DEEPSEEK_VAULT_REF) oauthManager.signInWithApiKey(key.key)
        }
    }
}
