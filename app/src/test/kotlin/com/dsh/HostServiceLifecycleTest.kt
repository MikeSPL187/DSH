package com.dsh

import android.app.Application
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.test.core.app.ApplicationProvider
import com.dsh.runtime.host.HostRuntimeHolder
import com.dsh.runtime.host.HostRuntimeManager
import com.dsh.runtime.host.HostService
import com.dsh.runtime.host.HostStopReason
import com.dsh.runtime.host.RootfsUpdateKind
import com.dsh.runtime.host.RuntimeStatus
import com.dsh.runtime.host.UpdateAssessment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class HostServiceLifecycleTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        HostService.startForegroundOverride = null
        HostService.setKeepAliveOnTaskRemoved(app, true)
        HostRuntimeHolder.hasRunningTasks = { false }
        HostRuntimeHolder.isUiVisible = { false }
        HostRuntimeHolder.manager = null
    }

    @After
    fun tearDown() {
        HostService.startForegroundOverride = null
        HostRuntimeHolder.hasRunningTasks = null
        HostRuntimeHolder.isUiVisible = null
        HostRuntimeHolder.manager = null
        HostRuntimeHolder.onTaskActivityChanged = null
    }

    @Test
    @Config(sdk = [34], application = Application::class)
    fun promotesWithSpecialUseForegroundTypeOnApi34() {
        val observedTypes = mutableListOf<Int>()
        HostService.startForegroundOverride = { _, _, _, fgsType ->
            observedTypes += fgsType
        }
        val controller = Robolectric.buildService(HostService::class.java).create()
        controller.withIntent(Intent(app, HostService::class.java).setAction(HostService.ACTION_START))
            .startCommand(0, 1)
        assertTrue(observedTypes.isNotEmpty())
        assertTrue(observedTypes.all { it == ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE })
        controller.destroy()
    }

    @Test
    @Config(sdk = [30], application = Application::class)
    fun promotesWithZeroTypeOnApi30() {
        val observedTypes = mutableListOf<Int>()
        HostService.startForegroundOverride = { _, _, _, fgsType ->
            observedTypes += fgsType
        }
        val controller = Robolectric.buildService(HostService::class.java).create()
        controller.withIntent(Intent(app, HostService::class.java).setAction(HostService.ACTION_START))
            .startCommand(0, 1)
        assertTrue(observedTypes.isNotEmpty())
        assertTrue(observedTypes.all { it == 0 })
        controller.destroy()
    }

    @Test
    @Config(sdk = [34], application = Application::class)
    fun catchesForegroundServiceStartNotAllowedExceptionAndStopsCleanly() {
        HostService.startForegroundOverride = { _, _, _, _ ->
            throw Api31FgsFactory.denied("background start denied")
        }
        val controller = Robolectric.buildService(HostService::class.java).create()
        val service = controller.get()
        controller.withIntent(Intent(app, HostService::class.java).setAction(HostService.ACTION_START))
            .startCommand(0, 7)
        assertTrue("service should self-stop when FGS start is denied", Shadows.shadowOf(service).isStoppedBySelf)
        controller.destroy()
    }

    @Test
    @Config(sdk = [34], application = Application::class)
    fun wakeLockTickDoesNotPollForeverWhenIdleAndWakesOnTaskActivity() {
        HostService.startForegroundOverride = { _, _, _, _ -> }
        HostRuntimeHolder.hasRunningTasks = { false }
        val controller = Robolectric.buildService(HostService::class.java).create()
        val service = controller.get()
        controller.withIntent(Intent(app, HostService::class.java).setAction(HostService.ACTION_START))
            .startCommand(0, 1)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse("idle service must not schedule wakeLockTick", service.isWakeLockTickScheduledForTest())

        // Появилась задача — колбэк onTaskActivityChanged будит syncWakeLockOnMain.
        HostRuntimeHolder.hasRunningTasks = { true }
        HostRuntimeHolder.onTaskActivityChanged?.invoke()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("active task must schedule wakeLockTick", service.isWakeLockTickScheduledForTest())

        // Задача закончилась — тик снимается.
        HostRuntimeHolder.hasRunningTasks = { false }
        HostRuntimeHolder.onTaskActivityChanged?.invoke()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse("finished task must stop wakeLockTick", service.isWakeLockTickScheduledForTest())
        controller.destroy()
    }

    @Test
    @Config(sdk = [34], application = Application::class)
    fun stopHostAndSelfUsesStopSelfResultAndDoesNotKillNewStartId() {
        HostService.startForegroundOverride = { _, _, _, _ -> }
        val stopStarted = CompletableDeferred<Unit>()
        val allowStopFinish = CompletableDeferred<Unit>()
        val stopCalls = mutableListOf<HostStopReason>()
        val fakeManager = object : HostRuntimeManager {
            override suspend fun getStatus(): RuntimeStatus = throw UnsupportedOperationException()
            override suspend fun isRootfsInstalled(): Boolean = false
            override suspend fun installedRootfsVersion(): String? = null
            override suspend fun availableRootfsVersion(): String? = null
            override suspend fun isRootfsUpdateAvailable(): Boolean = false
            override suspend fun rootfsUpdateKind(): RootfsUpdateKind = throw UnsupportedOperationException()
            override suspend fun installRootfs(onProgress: (Float, String) -> Unit): Result<Unit> = Result.success(Unit)
            override suspend fun updateBridgePlugin(version: String, onProgress: (Float, String) -> Unit): Result<String> = Result.success(version)
            override suspend fun installedBridgeVersion(): String? = null
            override suspend fun assessUpdates(): UpdateAssessment = throw UnsupportedOperationException()
            override suspend fun start(workspacePath: String): Result<RuntimeStatus> = throw UnsupportedOperationException()
            override suspend fun stop(): Result<Unit> = stop(HostStopReason.UI_CLOSED)
            override suspend fun stop(reason: HostStopReason): Result<Unit> {
                stopCalls += reason
                stopStarted.complete(Unit)
                withTimeout(5_000) { allowStopFinish.await() }
                return Result.success(Unit)
            }
        }
        HostRuntimeHolder.manager = fakeManager

        val controller = Robolectric.buildService(HostService::class.java).create()
        val service = controller.get()
        // Сначала пришёл USER_STOP (startId=1), пока manager.stop() выполняется, пришёл новый START (startId=2).
        controller.withIntent(Intent(app, HostService::class.java).setAction(HostService.ACTION_USER_STOP))
            .startCommand(0, 1)
        runBlocking { withTimeout(5_000) { stopStarted.await() } }
        controller.withIntent(Intent(app, HostService::class.java).setAction(HostService.ACTION_START))
            .startCommand(0, 2)
        allowStopFinish.complete(Unit)

        // Дадим serviceScope завершить post на Main Looper без лишней задержки.
        val deadline = System.currentTimeMillis() + 300L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(15)
        }
        assertEquals(listOf(HostStopReason.USER), stopCalls)
        assertFalse("stale startId=1 must not stop service restarted with startId=2", Shadows.shadowOf(service).isStoppedBySelf)
        controller.destroy()
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private object Api31FgsFactory {
    fun denied(message: String): RuntimeException =
        android.app.ForegroundServiceStartNotAllowedException(message)
}
