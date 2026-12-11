package com.dsh

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.dsh.feature.settings.logic.AutoFreq
import com.dsh.feature.settings.logic.Automation
import com.dsh.feature.settings.logic.AutomationStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

@RunWith(RobolectricTestRunner::class)
class AutomationLifecycleTest {

    private lateinit var app: Application
    private lateinit var js: JobScheduler

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        js = app.getSystemService(JobScheduler::class.java)
        js.cancelAll()
        ShadowPowerManager.reset()
        AutomationStore.init(app)
        AutomationStore.items.toList().forEach { AutomationStore.delete(it.id) }
    }

    @Test
    @Config(sdk = [26], application = Application::class)
    fun wifiConditionUsesUnmeteredNetworkTypeOnApi26() {
        val auto = Automation("a-wifi-26", "Wifi26", freq = AutoFreq.Hour, wifi = true)
        AutomationScheduler.schedule(app, auto)
        val job = js.allPendingJobs.single()
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, job.networkType)
    }

    @Test
    @Config(sdk = [27], application = Application::class)
    fun wifiConditionUsesUnmeteredNetworkTypeOnApi27() {
        val auto = Automation("a-wifi-27", "Wifi27", freq = AutoFreq.Hour, wifi = true)
        AutomationScheduler.schedule(app, auto)
        val job = js.allPendingJobs.single()
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, job.networkType)
    }

    @Test
    @Config(sdk = [28], application = Application::class)
    fun wifiConditionUsesNetworkRequestOnApi28() {
        val auto = Automation("a-wifi-28", "Wifi28", freq = AutoFreq.Hour, wifi = true)
        AutomationScheduler.schedule(app, auto)
        val job = js.allPendingJobs.single()
        assertNotNull("API 28+ wifi job must set NetworkRequest", job.requiredNetwork)
    }

    @Test
    @Config(sdk = [34], application = Application::class)
    fun hasActiveRunsTracksClaimAndRelease() {
        assertFalse(AutomationRunner.hasActiveRuns())
        assertTrue(AutomationRunner.claim("run-1", "Interrupted"))
        try {
            assertTrue(AutomationRunner.hasActiveRuns())
        } finally {
            AutomationRunner.release("run-1")
        }
        assertFalse(AutomationRunner.hasActiveRuns())
    }

    @Test
    @Config(sdk = [34], application = Application::class)
    fun withRunWakeLockAcquiresWithTimeoutAndReleasesEvenOnCancellation() = runBlocking {
        var heldInside = false
        var caughtCancel = false
        try {
            AutomationRunner.withRunWakeLock(app) {
                val latest = ShadowPowerManager.getLatestWakeLock()
                assertNotNull(latest)
                heldInside = latest.isHeld
                throw CancellationException("job stopped")
            }
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue(heldInside)
        assertTrue(caughtCancel)
        val latest = ShadowPowerManager.getLatestWakeLock()
        assertNotNull(latest)
        assertFalse("WakeLock must be released in finally on cancellation", latest.isHeld)
        val shadow = Shadows.shadowOf(latest)
        assertEquals("dsh:automation-run", shadow.tag)
        assertEquals(1, shadow.timesHeld)
        assertFalse(shadow.isReferenceCounted)
    }

    @Test
    @Config(sdk = [34], application = Application::class)
    fun timeReceiverHandlesBootPackageReplacedAndClockChangesOnlyForEnabledItems() {
        val enabled = Automation("enabled-1", "Enabled", on = true, freq = AutoFreq.Hour)
        val disabled = Automation("disabled-1", "Disabled", on = false, freq = AutoFreq.Hour)
        AutomationStore.upsert(enabled)
        AutomationStore.upsert(disabled)

        val receiver = AutomationTimeReceiver()

        // BOOT_COMPLETED: планирует только включённые.
        receiver.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(listOf(enabled.id), js.allPendingJobs.map { it.extras.getString("automation_id") })

        // MY_PACKAGE_REPLACED: пересоздаёт задания включённых.
        receiver.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertEquals(listOf(enabled.id), js.allPendingJobs.map { it.extras.getString("automation_id") })

        // TIME_SET / TIMEZONE_CHANGED: пересчитывает только включённые.
        js.cancelAll()
        receiver.onReceive(app, Intent(Intent.ACTION_TIME_CHANGED))
        assertEquals(listOf(enabled.id), js.allPendingJobs.map { it.extras.getString("automation_id") })

        js.cancelAll()
        receiver.onReceive(app, Intent(Intent.ACTION_TIMEZONE_CHANGED))
        assertEquals(listOf(enabled.id), js.allPendingJobs.map { it.extras.getString("automation_id") })

        // Неизвестный action игнорируется.
        js.cancelAll()
        receiver.onReceive(app, Intent("com.example.UNKNOWN"))
        assertTrue(js.allPendingJobs.isEmpty())
    }

    @Test
    @Config(sdk = [34], application = Application::class)
    fun shouldNotifyAutomationTruthTableCoversAllGlobalAndItemRules() {
        // globalRule = "never" -> всегда false.
        for (item in listOf("always", "changes", "err")) {
            for (ok in listOf(true, false)) {
                for (changed in listOf(true, false)) {
                    assertFalse("never/$item/$ok/$changed", shouldNotifyAutomation("never", item, ok, changed))
                }
            }
        }
        // globalRule = "err" -> только при ошибке (!ok), независимо от itemRule.
        for (item in listOf("always", "changes", "err")) {
            assertFalse("err/$item/ok=true/changed=true", shouldNotifyAutomation("err", item, ok = true, changed = true))
            assertFalse("err/$item/ok=true/changed=false", shouldNotifyAutomation("err", item, ok = true, changed = false))
            assertTrue("err/$item/ok=false/changed=false", shouldNotifyAutomation("err", item, ok = false, changed = false))
            assertTrue("err/$item/ok=false/changed=true", shouldNotifyAutomation("err", item, ok = false, changed = true))
        }
        // globalRule = "always" -> действует правило конкретной автоматизации.
        assertTrue(shouldNotifyAutomation("always", "always", ok = true, changed = false))
        assertTrue(shouldNotifyAutomation("always", "always", ok = false, changed = false))

        assertFalse(shouldNotifyAutomation("always", "changes", ok = true, changed = false))
        assertTrue(shouldNotifyAutomation("always", "changes", ok = true, changed = true))
        assertTrue(shouldNotifyAutomation("always", "changes", ok = false, changed = false))

        assertFalse(shouldNotifyAutomation("always", "err", ok = true, changed = true))
        assertTrue(shouldNotifyAutomation("always", "err", ok = false, changed = false))
    }
}
