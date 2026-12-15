package com.dsh

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dsh.runtime.host.HostRuntimeManager
import com.dsh.runtime.host.RuntimePhase
import com.dsh.runtime.host.RuntimeStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File

/**
 * Ворота запуска приложения. Пока что-то не готово, показывает свой экран и возвращает false:
 * проверка Linux, установка или обязательная переустановка, доступ к папке проектов,
 * Host запускается в фоне, чтобы сохранённые чаты и настройки были доступны сразу.
 * Первый запуск (онбординг) ворота пропускают — у него свои шаги.
 *
 */
@Composable
internal fun StartupGate(
    runtimeUi: AppRuntimeUiState,
    ui: AppUiState,
    runtimeManager: HostRuntimeManager,
    status: RuntimeStatus,
    activeWorkspace: File,
    openAllFilesSettings: () -> Unit,
    scope: CoroutineScope,
): Boolean {
    val context = LocalContext.current
    var rootfsReinstalling by remember { mutableStateOf(false) }
    /**
     * Подсказка при запуске — только если образ **обязательно** нужно переустановить.
     *
     * Сравнивает `rootfsUpdateKind` по частям версии: MANDATORY — только при смене части rootfs
     * или dsh. Отстающие плагины — дело настроек: их можно обновить на месте,
     * прерывать запуск ради них не нужно.
     */
    LaunchedEffect(runtimeUi.rootfsReady) {
        if (runtimeUi.rootfsReady != true) return@LaunchedEffect
        val installed = runtimeManager.installedRootfsVersion()
        val available = runtimeManager.availableRootfsVersion()
        runtimeUi.installedRootfsVersion = installed
        runtimeUi.availableRootfsVersion = available
        val kind = com.dsh.core.model.runSuspendCatching { runtimeManager.rootfsUpdateKind() }
            .getOrDefault(com.dsh.runtime.host.RootfsUpdateKind.NONE)
        val mandatory = kind == com.dsh.runtime.host.RootfsUpdateKind.MANDATORY
        runtimeUi.rootfsUpdateAvailable = mandatory
        runtimeUi.showRootfsUpdatePrompt = mandatory
    }

    if (runtimeUi.showRootfsUpdatePrompt) {
        val c = com.dsh.core.designsystem.Dsh.colors
        val installedVer = runtimeUi.installedRootfsVersion.orEmpty()
        val availableVer = runtimeUi.availableRootfsVersion.orEmpty()
        val transitionLine = when {
            installedVer.isNotBlank() && availableVer.isNotBlank() -> "$installedVer  →  $availableVer"
            availableVer.isNotBlank() -> availableVer
            else -> installedVer
        }
        com.dsh.core.designsystem.DshDialog(
            onDismiss = { runtimeUi.showRootfsUpdatePrompt = false },
            title = stringResource(R.string.runtime_update_title),
            closeLabel = stringResource(R.string.runtime_update_later),
            description = stringResource(R.string.runtime_update_desc, availableVer, installedVer),
            content = {
                com.dsh.core.designsystem.DshBox {
                    androidx.compose.foundation.layout.Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                    ) {
                        com.dsh.core.designsystem.DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                            androidx.compose.material3.Icon(
                                com.dsh.core.designsystem.DshGlyphs.Box,
                                contentDescription = null,
                                modifier = androidx.compose.ui.Modifier.size(20.dp),
                            )
                        }
                        androidx.compose.foundation.layout.Column {
                            androidx.compose.material3.Text(
                                text = stringResource(R.string.runtime_linux_env),
                                style = com.dsh.core.designsystem.Dsh.type.itemTitle,
                                color = c.ink,
                            )
                            if (transitionLine.isNotEmpty()) {
                                androidx.compose.material3.Text(
                                    text = transitionLine,
                                    style = com.dsh.core.designsystem.Dsh.type.footnote,
                                    color = c.muted,
                                )
                            }
                        }
                    }
                }
            },
            footer = {
                com.dsh.core.designsystem.DshDialogButton(
                    text = stringResource(R.string.runtime_update_later),
                    primary = false,
                    enabled = true,
                    onClick = { runtimeUi.showRootfsUpdatePrompt = false },
                )
                com.dsh.core.designsystem.DshDialogButton(
                    text = stringResource(R.string.runtime_update_now),
                    primary = true,
                    enabled = true,
                    onClick = {
                        runtimeUi.showRootfsUpdatePrompt = false
                        runtimeUi.rootfsUpdateAvailable = false
                        runtimeUi.forceRootfsInstall = true
                        runtimeUi.rootfsReady = false
                        runtimeUi.hostProgressReady = false
                        StartupGateMemory.passed = false
                        rootfsReinstalling = true
                        scope.launch {
                            com.dsh.core.model.runSuspendCatching { runtimeManager.stop() }
                            runtimeUi.rootfsInstallAttempt += 1
                        }
                    },
                )
            },
        )
    }


    val requiresLinux = ui.requiresLinuxRuntime

    LaunchedEffect(runtimeUi.rootfsInstallAttempt, requiresLinux) {
        if (!runtimeUi.forceRootfsInstall && runtimeManager.isRootfsInstalled()) {
            runtimeUi.forceRootfsInstall = false
            runtimeUi.rootfsReady = true
            return@LaunchedEffect
        }
        // В режиме мгновенного «Общения» / «Инкогнито» не качаем Linux (0 мс старт).
        if (!requiresLinux && !runtimeUi.forceRootfsInstall) {
            runtimeUi.rootfsReady = false
            return@LaunchedEffect
        }
        // Рабочий старый rootfs сам не перезаписывается: подсказка — только при **обязательной**
        // переустановке и с подтверждением; отстающие плагины запуск не держат (обновляются в настройках).
        val installedVersion = runtimeManager.installedRootfsVersion()
        val availableVersion = runtimeManager.availableRootfsVersion()
        val rootfsFilesPresent = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            java.io.File(context.filesDir, "rootfs/etc/os-release").isFile ||
                java.io.File(context.filesDir, "rootfs/usr/bin/env").isFile
        }
        val kind = com.dsh.core.model.runSuspendCatching { runtimeManager.rootfsUpdateKind() }
            .getOrDefault(com.dsh.runtime.host.RootfsUpdateKind.NONE)
        if (!runtimeUi.forceRootfsInstall && rootfsFilesPresent &&
            kind == com.dsh.runtime.host.RootfsUpdateKind.MANDATORY
        ) {
            runtimeUi.installedRootfsVersion = installedVersion
            runtimeUi.availableRootfsVersion = availableVersion
            runtimeUi.rootfsUpdateAvailable = true
            runtimeUi.showRootfsUpdatePrompt = true
            runtimeUi.rootfsReady = true
            return@LaunchedEffect
        }
        runtimeUi.rootfsReady = false
        runtimeUi.rootfsSetupError = null
        val result = try {
            runtimeManager.installRootfs { progress, message ->
                runtimeUi.rootfsSetupProgress = progress to message
            }
        } finally {
            runtimeUi.forceRootfsInstall = false
        }
        result.exceptionOrNull()?.let { error ->
            runtimeUi.rootfsSetupError = error.message ?: context.getString(R.string.rootfs_install_failed)
        }
        if (result.isSuccess) {
            runtimeUi.rootfsReady = true
            rootfsReinstalling = false
        }
    }

    // Локальный Host — только когда нужен Linux/Агент и rootfs готов.
    LaunchedEffect(runtimeUi.rootfsReady, ui.hasAllFilesAccess, requiresLinux) {
        // На первом запуске Host ждёт выбора папки: он монтирует её в контейнер.
        if (requiresLinux && runtimeUi.rootfsReady == true && ui.hasAllFilesAccess &&
            (status.phase == RuntimePhase.STOPPED ||
                status.phase == RuntimePhase.UNINSTALLED ||
                status.phase == RuntimePhase.ERROR)
        ) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runtimeManager.warmUp(activeWorkspace.absolutePath)
            }
        }
    }

    if (!requiresLinux && !runtimeUi.forceRootfsInstall && !rootfsReinstalling) {
        return true
    }

    if (!runtimeUi.showOnboarding && runtimeUi.rootfsReady == null) {
        com.dsh.feature.runtime.HostStartScreen(status = stringResource(R.string.runtime_checking))
        return false
    }

    val returnToDirectChat: () -> Unit = {
        rootfsReinstalling = false
        runtimeUi.forceRootfsInstall = false
        ui.chatMode = com.dsh.core.model.ChatMode.DIRECT
        ui.escalatedToAgent = false
        ui.activePage = ActivePage.CHAT
    }

    if (!runtimeUi.showOnboarding && runtimeUi.rootfsReady != true) {
        // Переустановка Linux (обязательное обновление): тот же блок, что на шаге 3 первого запуска.
        val install = rememberFriendlyLinuxInstall(runtimeUi)
        com.dsh.feature.runtime.LinuxSetupScreen(
            install = install,
            onRetry = {
                if (rootfsReinstalling) runtimeUi.forceRootfsInstall = true
                runtimeUi.rootfsInstallAttempt++
            },
            onCopyReport = if (install.hostFailed) {
                {
                    scope.launch {
                        val current = runtimeManager.getStatus()
                        copyHostStartupReport(context, current, current.lastError ?: runtimeUi.hostStartupDetail)
                    }
                }
            } else null,
            onCancel = returnToDirectChat,
        )
        return false
    }

    // При первом входе нужен «Доступ ко всем файлам», без него дальше нельзя.
    if (!runtimeUi.showOnboarding && !ui.hasAllFilesAccess) {
        val gateActivity = androidx.activity.compose.LocalActivity.current
        com.dsh.feature.runtime.StorageAccessScreen(
            onAllow = openAllFilesSettings,
            onPrivate = {
                scope.launch {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        StorageAccess.choosePrivateWorkspace(context)
                    }
                    ui.hasAllFilesAccess = true
                    // Пути рабочей папки вычисляются при создании экрана: пересоздаём его.
                    gateActivity?.recreate()
                }
            },
            onCancel = returnToDirectChat,
        )
        return false
    }

    // При каждом следующем открытии — ждём настоящей готовности Host (markReady / RUNNING).
    // Порта мало: DSH слушает порт ещё до того, как напечатает Web URL, а модели,
    // плагины и сессии ещё не готовы — главный экран был бы пустым или с «Не готово».
    LaunchedEffect(runtimeUi.rootfsReady, runtimeUi.hostRetryKey, ui.hasAllFilesAccess, requiresLinux) {
        if (!requiresLinux || runtimeUi.rootfsReady != true || !ui.hasAllFilesAccess) return@LaunchedEffect
        val startedAt = System.currentTimeMillis()
        while (!runtimeUi.hostProgressReady) {
            if (System.currentTimeMillis() - startedAt > 90_000L) {
                runtimeUi.hostStartupError = true
                runtimeUi.hostStartupDetail = context.getString(R.string.host_startup_timeout)
                break
            }
            val current = com.dsh.core.model.runSuspendCatching { runtimeManager.getStatus() }.getOrNull()
            if (current == null) {
                kotlinx.coroutines.delay(300)
                continue
            }
            when {
                current.phase == RuntimePhase.RUNNING -> {
                    runtimeUi.hostProgressReady = true
                    StartupGateMemory.passed = true
                    runtimeUi.hostStartupError = false
                    runtimeUi.hostStartupDetail = null
                }
                isPreviousHostFailure(current, startedAt) ->
                    kotlinx.coroutines.delay(300) // Ошибка прошлой попытки: новый запуск ещё не сменил статус.
                current.phase == RuntimePhase.ERROR -> {
                    runtimeUi.hostStartupError = true
                    runtimeUi.hostStartupDetail = hostFailureDetail(current, includeTail = runtimeUi.showOnboarding)
                    break
                }
                else -> kotlinx.coroutines.delay(300)
            }
        }
    }
    // Cached chats/settings stay usable through Host startup and data hydration.
    // Do not replace an already visible chat when RUNNING/account/plugin states arrive.
    return true
}

/** Ошибка прошлой попытки не должна обрывать повтор до публикации нового STARTING. */
internal fun isPreviousHostFailure(s: RuntimeStatus, startedAt: Long): Boolean =
    s.phase == RuntimePhase.ERROR && s.updatedAtMillis < startedAt

/** Причина сбоя Host и последние строки вывода (уже без секретов), для экрана и отчёта. */
internal fun hostFailureDetail(s: RuntimeStatus, includeTail: Boolean = true): String? {
    val tail = if (includeTail) s.logTail.takeLast(20).joinToString("\n") else ""
    return listOfNotNull(s.lastError?.takeIf { it.isNotBlank() }, tail.takeIf { it.isNotBlank() })
        .distinct().joinToString("\n\n").ifBlank { null }
}

/** Только очищенный статус раннера: порт и токен в отчёт не попадают. */
internal fun hostStartupReport(status: RuntimeStatus, detail: String? = status.lastError): String = buildString {
    appendLine("DSH Host startup failed")
    appendLine("device: ${android.os.Build.BRAND} ${android.os.Build.MODEL}")
    appendLine("android: ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})")
    appendLine("abi: ${android.os.Build.SUPPORTED_ABIS.joinToString()}")
    detail?.takeIf { it.isNotBlank() }?.let { appendLine("error: $it") }
    status.logTail.forEach { appendLine(it) }
}

internal fun copyHostStartupReport(context: android.content.Context, status: RuntimeStatus, detail: String? = status.lastError) {
    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        ?: return
    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("DSH host startup", hostStartupReport(status, detail)))
    android.widget.Toast.makeText(context, R.string.host_startup_copied, android.widget.Toast.LENGTH_SHORT).show()
}
