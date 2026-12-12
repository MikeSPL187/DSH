package com.dsh.feature.settings.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** G-10: очистка не идёт по ссылкам, не трогает временную папку Host и чистит журналы только в папке журналов. */
class StorageCleanTest {
    @Test
    fun cacheCleanDoesNotFollowLinksOrTouchProotTmp() {
        val root = Files.createTempDirectory("storage").toFile()
        val outside = File(root, "outside").apply { mkdirs(); File(this, "keep.txt").writeText("user data") }
        val cache = File(root, "cache").apply { mkdirs() }
        File(cache, "junk.bin").writeText("x".repeat(100))
        File(cache, "proot-tmp").mkdirs(); File(cache, "proot-tmp/live").writeText("in use")
        Files.createSymbolicLink(File(cache, "link").toPath(), outside.toPath())

        StorageScanner.cleanCache(listOf(cache))
        assertTrue(File(outside, "keep.txt").isFile)
        assertTrue(File(cache, "proot-tmp/live").isFile)
        assertEquals(setOf("proot-tmp"), cache.list()!!.toSet())
    }

    @Test
    fun onlyOldFilesOfTheLogsFolderAreLogs() {
        val root = Files.createTempDirectory("logs").toFile()
        val logs = File(root, "logs").apply { mkdirs() }
        val old = System.currentTimeMillis() - 30L * 86_400_000
        File(logs, "host_1.log").apply { writeText("a"); setLastModified(old) }
        File(logs, "host_2.log").writeText("fresh")
        // Журналы сессий Host в другой папке — не наши.
        File(root, "rootfs/root/.dsh/sessions/logs").mkdirs()
        File(root, "rootfs/root/.dsh/sessions/logs/s.log").apply { writeText("session"); setLastModified(old) }
        assertEquals(listOf("host_1.log"), StorageScanner.oldLogs(logs).map { it.name })
    }

    @Test
    fun singlePassScanRootsCategorizesAllBucketsAndSkipsSymlinks() {
        val root = Files.createTempDirectory("storage_single_pass").toFile()
        try {
            val appData = File(root, "appData").apply { mkdirs() }
            val rootfs = File(appData, "files/rootfs").apply { mkdirs() }
            val workspace = File(appData, "files/workspace").apply { mkdirs() }
            val cache = File(appData, "cache").apply { mkdirs() }
            val extCache = File(root, "extCache").apply { mkdirs() }
            val logs = File(appData, "files/logs").apply { mkdirs() }
            val checkpoints = File(appData, "files/checkpoints").apply { mkdirs() }
            val outside = File(root, "outside").apply { mkdirs(); File(this, "big.bin").writeBytes(ByteArray(999)) }

            File(rootfs, "bin.dat").writeBytes(ByteArray(100))
            File(workspace, "code.kt").writeBytes(ByteArray(50))
            File(cache, "c1.tmp").writeBytes(ByteArray(20))
            File(extCache, "c2.tmp").writeBytes(ByteArray(30))
            File(checkpoints, "cp1.snap").writeBytes(ByteArray(40))
            File(appData, "files/misc.db").writeBytes(ByteArray(15))
            val now = 1_700_000_000_000L
            File(logs, "old.log").apply { writeBytes(ByteArray(25)); setLastModified(now - 10 * 86_400_000L) }
            File(logs, "fresh.log").apply { writeBytes(ByteArray(10)); setLastModified(now - 1_000L) }
            Files.createSymbolicLink(File(rootfs, "sym_outside").toPath(), outside.toPath())

            val usage = StorageScanner.scanRoots(
                appDataRoot = appData,
                rootfs = rootfs,
                workspace = workspace,
                cacheDir = cache,
                externalCacheDir = extCache,
                logsDir = logs,
                checkpointsDir = checkpoints,
                deviceTotalBytes = 10_000L,
                nowMillis = now,
            )
            assertEquals(100L, usage.linux)
            assertEquals(50L, usage.projects)
            assertEquals(50L, usage.cache)
            assertEquals(40L, usage.checkpoints)
            assertEquals(25L, usage.logs)
            // other = checkpoints(40) + misc(15) + old.log(25) + fresh.log(10) = 90
            assertEquals(90L, usage.other)
            assertEquals(10_000L, usage.device)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun hostStatsResetsCpuCountersWhenPidChanges() {
        val stats = HostStats()
        assertEquals(null, stats.computeCpuPercent(pid = 100L, totalTicks = 500L, nowNanos = 1_000_000_000L, cores = 2))
        // +100 ticks in 1s across 2 cores => (100/100)/1/2 * 100 = 50%
        assertEquals(50, stats.computeCpuPercent(pid = 100L, totalTicks = 600L, nowNanos = 2_000_000_000L, cores = 2))
        // PID restarted -> must reset and return null instead of mixing old ticks
        assertEquals(null, stats.computeCpuPercent(pid = 200L, totalTicks = 10L, nowNanos = 3_000_000_000L, cores = 2))
        // Next sample on new PID computes cleanly: +50 ticks in 1s across 2 cores => 25%
        assertEquals(25, stats.computeCpuPercent(pid = 200L, totalTicks = 60L, nowNanos = 4_000_000_000L, cores = 2))
    }

    @Test
    fun utf8ByteLengthMatchesToByteArrayWithoutAllocating() {
        val samples = listOf(
            "",
            "hello world",
            "Привет, мир!",
            "日本語テスト",
            "Emoji 🚀🌍👨‍👩‍👧‍👦 mix 123",
        )
        for (sample in samples) {
            assertEquals(
                "Mismatch for '$sample'",
                sample.toByteArray(Charsets.UTF_8).size.toLong(),
                com.dsh.feature.settings.ui.utf8ByteLength(sample),
            )
        }
    }
}
