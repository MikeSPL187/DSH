package com.dsh

import android.app.Activity
import android.app.Application
import android.view.WindowManager
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class BiometricGateTest {

    @Before
    fun setUp() {
        BiometricLock.resetForTest()
    }

    @After
    fun tearDown() {
        BiometricLock.resetForTest()
    }

    @Test
    @Config(sdk = [34], application = Application::class)
    fun gracePeriodUsesMonotonicClockAndLocksOnBackwardJump() {
        var now = 10_000L
        BiometricLock.clockMs = { now }
        BiometricLock.locked = false

        BiometricLock.onPause()
        // В пределах 60 секунд — остаётся разблокированным.
        now = 69_999L
        BiometricLock.onResume()
        assertFalse(BiometricLock.locked)

        // После 60 секунд — блокируется.
        now = 70_001L
        BiometricLock.onResume()
        assertTrue(BiometricLock.locked)

        // Отрицательный скачок часов (elapsed < 0) — fail-closed блокировка.
        BiometricLock.locked = false
        now = 50_000L
        BiometricLock.onPause()
        now = 40_000L
        BiometricLock.onResume()
        assertTrue(BiometricLock.locked)
    }

    @Test
    @Config(sdk = [30], application = Application::class)
    fun api30SetsAndClearsFlagSecureForRecentsProtection() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        applyRecentsProtection(activity, protect = true)
        assertTrue((activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0)
        applyRecentsProtection(activity, protect = false)
        assertFalse((activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0)
        controller.destroy()
    }

    @Test
    @Config(sdk = [32], application = Application::class)
    fun api32SetsAndClearsFlagSecureForRecentsProtection() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        applyRecentsProtection(activity, protect = true)
        assertTrue((activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0)
        applyRecentsProtection(activity, protect = false)
        assertFalse((activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0)
        controller.destroy()
    }

    @Test
    @Config(sdk = [33], application = Application::class)
    fun api33UsesSetRecentsScreenshotEnabledInsteadOfFlagSecure() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        applyRecentsProtection(activity, protect = true)
        assertFalse((activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0)
        applyRecentsProtection(activity, protect = false)
        controller.destroy()
    }

    @Test
    @Config(sdk = [34], application = Application::class)
    fun refreshAvailabilityUpdatesObservableState() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val manager = app.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        val shadow = org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(manager)

        shadow.setCanAuthenticate(true)
        assertTrue(BiometricLock.refreshAvailability(app))
        assertTrue(BiometricLock.isAvailable)

        shadow.setCanAuthenticate(false)
        assertFalse(BiometricLock.refreshAvailability(app))
        assertFalse(BiometricLock.isAvailable)
    }
}
