package com.dsh.benchmark

import android.content.Intent
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val TARGET = "app.dsh.mobile.benchmark"

@RunWith(AndroidJUnit4::class)
class DshStartupBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()

    // Initial display only: this does not assert Host readiness or onboarding completion.
    @Test fun initialDisplay() = benchmark.measureRepeated(
        packageName = TARGET, metrics = listOf(StartupTimingMetric()), iterations = 10,
        startupMode = StartupMode.COLD, compilationMode = CompilationMode.None(),
        setupBlock = { pressHome() },
    ) { startActivityAndWait() }
}

@RunWith(AndroidJUnit4::class)
class DshRenderingBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()

    @Test fun directory100() = scroll("files", 100)
    @Test fun directory1000() = scroll("files", 1000)
    @Test fun directory10000() = scroll("files", 10000)
    @Test fun longChat() = scroll("chat")
    @Test fun streamingChat() = scroll("stream")

    @Test fun openDirectory10000() = benchmark.measureRepeated(
        packageName = TARGET,
        metrics = listOf(FrameTimingMetric()),
        iterations = 5,
        compilationMode = CompilationMode.None(),
        setupBlock = {
            killProcess()
            startActivityAndWait(
                Intent().setClassName(TARGET, "com.dsh.PerformanceFixtureActivity")
                    .putExtra("scenario", "files")
                    .putExtra("count", 10_000)
                    .putExtra("deferMount", true),
            )
            assertTrue(
                "Deferred benchmark fixture did not become ready",
                device.wait(Until.hasObject(By.text("Open benchmark directory")), 60_000),
            )
        },
    ) {
        val openButton = device.findObject(By.text("Open benchmark directory"))
        assertTrue("Open benchmark directory action missing", openButton != null)
        openButton!!.click()
        assertTrue(
            "Directory entries failed to render after open",
            device.wait(Until.hasObject(By.text("folder-00000")), 30_000),
        )
        assertTrue(
            "Directory header missing expected count=10000",
            device.wait(Until.hasObject(By.textStartsWith("Benchmark (10000)")), 5_000),
        )
    }

    @Test fun streamingChatBuffered() = benchmark.measureRepeated(
        packageName = TARGET,
        metrics = listOf(FrameTimingMetric()),
        iterations = 5,
        compilationMode = CompilationMode.None(),
        setupBlock = {
            killProcess()
            startActivityAndWait(
                Intent().setClassName(TARGET, "com.dsh.PerformanceFixtureActivity")
                    .putExtra("scenario", "stream_buffered")
                    .putExtra("deferStart", true),
            )
            assertTrue(
                "Buffered stream workload failed to mount",
                device.wait(Until.hasObject(By.textContains("answer-399")), 30_000),
            )
            assertTrue(
                "Buffered stream start trigger missing",
                device.wait(Until.hasObject(By.text("Start stream")), 5_000),
            )
        },
    ) {
        val startButton = device.findObject(By.text("Start stream"))
        assertTrue("Start stream trigger missing", startButton != null)
        startButton!!.click()
        val x = device.displayWidth / 2
        val top = device.displayHeight * 30 / 100
        val bottom = device.displayHeight * 75 / 100
        repeat(6) {
            device.swipe(x, top, x, bottom, 30)
            device.swipe(x, bottom, x, top, 30)
        }
        // Гарантируем, что нижний streaming_assistant элемент возвращён в viewport перед проверкой финального токена.
        repeat(3) {
            device.swipe(x, bottom, x, top, 15)
        }
        assertTrue(
            "Buffered stream did not finish publishing final token",
            device.wait(Until.hasObject(By.textContains("streaming-1999")), 15_000),
        )
    }

    private fun scroll(scenario: String, count: Int = 1000) = benchmark.measureRepeated(
        packageName = TARGET, metrics = listOf(FrameTimingMetric()), iterations = 5,
        compilationMode = CompilationMode.None(),
        setupBlock = {
            killProcess()
            startActivityAndWait(Intent().setClassName(TARGET, "com.dsh.PerformanceFixtureActivity")
                .putExtra("scenario", scenario).putExtra("count", count))
            val loaded = if (scenario == "files") By.text("folder-00000") else By.textContains("answer-399")
            assertTrue("Workload failed to become visible", device.wait(Until.hasObject(loaded), 30_000))
            if (scenario == "files") {
                assertTrue(
                    "Benchmark directory fixture header missing expected count=$count",
                    device.wait(Until.hasObject(By.textStartsWith("Benchmark ($count)")), 5_000),
                )
            }
        },
    ) {
        val x = device.displayWidth / 2
        val top = device.displayHeight * 30 / 100
        val bottom = device.displayHeight * 75 / 100
        repeat(6) {
            device.swipe(x, top, x, bottom, 30)
            device.swipe(x, bottom, x, top, 30)
        }
    }
}
