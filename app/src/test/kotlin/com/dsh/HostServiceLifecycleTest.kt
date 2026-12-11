package com.dsh

import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.dsh.runtime.host.HostRuntimeHolder
import com.dsh.runtime.host.HostRuntimeManager
import com.dsh.runtime.host.HostService
import com.dsh.runtime.host.HostStopReason
import kotlinx.coroutines.CompletableDeferred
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
import java.lang.reflect.Proxy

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
            throw ForegroundServiceStartNotAllowedException("background start denied")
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
        val fakeManager = Proxy.newProxyInstance(
            HostRuntimeManager::class.java.classLoader,
            arrayOf(HostRuntimeManager::class.java),
        ) { _, method, args ->
            if (method.name == "stop") {
                stopCalls += args[0] as HostStopReason
                stopStarted.complete(Unit)
                // Сразу вернуть управление после сигнала не получится в простом Proxy для suspend,
                // поэтому блокируемся на короткое ожидание пока тест не пришлёт новый startCommand.
                kotlinx.coroutines.runBlocking { allowStopFinish.await() }
                Unit
            } else {
                null
            }
        } as HostRuntimeManager
        HostRuntimeHolder.manager = fakeManager

        val controller = Robolectric.buildService(HostService::class.java).create()
        val service = controller.get()
        // Сначала пришёл USER_STOP (startId=1), пока manager.stop() выполняется, пришёл новый START (startId=2).
        controller.withIntent(Intent(app, HostService::class.java).setAction(HostService.ACTION_USER_STOP))
            .startCommand(0, 1)
        kotlinx.coroutines.runBlocking { stopStarted.await() }
        controller.withIntent(Intent(app, HostService::class.java).setAction(HostService.ACTION_START))
            .startCommand(0, 2)
        allowStopFinish.complete(Unit)

        // Дадим serviceScope завершить post на Main Looper.
        val deadline = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEquals(listOf(HostStopReason.USER), stopCalls)
        // Robolectric ShadowService: stopSelfResult(1) после startId=2 возвращает false, но в ShadowService
        // isStoppedBySelf может выставляться только когда stopSelfResult вернул true.
        assertFalse("stale startId=1 must not stop service restarted with startId=2", Shadows.shadowOf(service).isStoppedBySelf)
        controller.destroy()
    }
}
