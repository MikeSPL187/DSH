package com.dsh.core.data

import com.dsh.core.model.PluginBundleItem
import com.dsh.core.model.PluginManagerSnapshot
import com.dsh.core.protocol.DshClientProtocol
import com.dsh.core.protocol.ForwardedWaterfall
import com.dsh.core.protocol.RemoteResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class Wave56RepositoryAndOomTest {

    @Test
    fun `PluginsRepository setBundleEnabled rolls back UI state on application failed`() = runBlocking {
        val snapshot = PluginManagerSnapshot(
            experimentalBundles = listOf(
                PluginBundleItem(
                    packageName = "@deepseek-ai/dsh-experimental-terminal-bundle",
                    title = "Terminal",
                    description = "PTY",
                    isExperimental = true,
                    enabled = false,
                ),
            ),
        )
        val client = Proxy.newProxyInstance(
            DshClientProtocol::class.java.classLoader,
            arrayOf(DshClientProtocol::class.java),
        ) { _, m, _ ->
            when (m.name) {
                "getPluginInventorySnapshot" -> RemoteResult.Failure("test", "skip")
                "getPluginManagerSnapshot" -> RemoteResult.Success(snapshot)
                "getPluginRows" -> RemoteResult.Success(emptyList<Any>())
                "rpcRaw" -> RemoteResult.Success(
                    hostOk("""{"application":"failed","error":{"code":"plugin/boom","message":"apply failed"}}"""),
                )
                "toString" -> "FakePluginsClient"
                "hashCode" -> 0
                "equals" -> false
                else -> error("unexpected ${m.name}")
            }
        } as DshClientProtocol

        val repo = PluginsRepository(client, HostCalls(client))
        repo.refreshPluginInventory("local-host")
        assertFalse(repo.pluginManagerSnapshotFlow.value!!.experimentalBundles.single().enabled)

        val result = repo.setBundleEnabled("local-host", "@deepseek-ai/dsh-experimental-terminal-bundle", true)
        assertTrue("application=failed must return Result.failure", result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("apply failed"))
        assertFalse(
            "UI state must roll back to false after application=failed",
            repo.pluginManagerSnapshotFlow.value!!.experimentalBundles.single().enabled,
        )
    }

    @Test
    fun `SpeechRepository propagates Host ok false failures via valueOrThrow`() = runBlocking {
        val host = FakeHost { _, _ ->
            """{"result":{"ok":false,"error":{"code":"speech/provider-unavailable"}}}"""
        }
        val speech = SpeechRepository(HostCalls(host.client))

        val cfg = speech.speechConfigure("local-host", "whisper", "en")
        assertTrue(cfg.isFailure)
        assertEquals("speech/provider-unavailable", cfg.exceptionOrNull()?.message)

        val prep = speech.speechPrepare("local-host", "whisper", null)
        assertTrue(prep.isFailure)
        assertEquals("speech/provider-unavailable", prep.exceptionOrNull()?.message)

        val cancel = speech.speechCancelPrepare("local-host", "whisper")
        assertTrue(cancel.isFailure)
        assertEquals("speech/provider-unavailable", cancel.exceptionOrNull()?.message)
    }

    @Test
    fun `TasksRepository deleteSchedule parses JSON strictly instead of substring matching`() = runBlocking {
        val fakeErrorWithSubstring = FakeHost { method, _ ->
            if (method == "schedule/delete") {
                """{"result":{"ok":false,"error":{"code":"denied","message":"cannot set \"deleted\":true"}}}"""
            } else {
                null
            }
        }
        val tasks1 = TasksRepository(fakeErrorWithSubstring.client, HostCalls(fakeErrorWithSubstring.client), CoroutineScope(Dispatchers.Unconfined))
        assertFalse(tasks1.deleteSchedule("local-host", "s1", "id-1"))

        val spacedJson = FakeHost { method, _ ->
            when (method) {
                "schedule/delete" -> """{"result":{"ok":true,"value":{"deleted": true}}}"""
                "schedule/catalog" -> hostOk("[]")
                else -> null
            }
        }
        val tasks2 = TasksRepository(spacedJson.client, HostCalls(spacedJson.client), CoroutineScope(Dispatchers.Unconfined))
        assertTrue(tasks2.deleteSchedule("local-host", "s1", "id-1"))
    }

    @Test
    fun `ApprovalsRepository cancels hold timers on repeat, respond, and clearSession`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val host = FakeHost { _, _ -> null }
        val approvals = ApprovalsRepository(host.client, scope)
        try {
            val wf1 = ForwardedWaterfall("local-host", "approval/request", "e1", "s1", JsonObject(emptyMap()))
            val wf2 = ForwardedWaterfall("local-host", "user-questions/request", "q1", "s1", JsonObject(emptyMap()))

            approvals.onWaterfall("local-host", wf1)
            approvals.onWaterfall("local-host", wf1) // repeat must cancel previous hold timer
            assertEquals(1, approvals.activeHoldCount())

            approvals.respondApprovalWaterfall("local-host", "e1", approved = true)
            assertEquals(0, approvals.activeHoldCount())

            approvals.onWaterfall("local-host", wf1)
            approvals.onWaterfall("local-host", wf2)
            assertEquals(2, approvals.activeHoldCount())

            approvals.clearSession("local-host", "s1")
            assertEquals(0, approvals.activeHoldCount())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `StreamingTextBuffer bounds buffer to MAX_STREAM_CHARS without splitting surrogate pairs`() = runBlocking {
        assertEquals(256 * 1024, StreamingTextBuffer.MAX_STREAM_CHARS)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val stream = StreamingTextBuffer(scope, coalesceMs = 1L, maxChars = 16)
            stream.append("😀".repeat(20), baseline = false) // 40 UTF-16 chars
            val snap = withTimeout(5_000) { stream.snapshots.first { it.isNotEmpty() } }
            assertTrue("Snapshot length must be <= 16, was ${snap.length}", snap.length <= 16)
            assertFalse("First char must not be an orphaned low surrogate", Character.isLowSurrogate(snap.first()))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `ClaudeCodeMods parseBandNode caps total node count at MAX_BAND_NODES`() {
        assertEquals(512, MAX_BAND_NODES)
        val manyChildren = JsonArray((1..5_000).map { i ->
            JsonObject(
                mapOf(
                    "type" to JsonPrimitive("Text"),
                    "props" to JsonObject(mapOf("text" to JsonPrimitive("item-$i"))),
                ),
            )
        })
        val tree = JsonObject(
            mapOf(
                "type" to JsonPrimitive("Box"),
                "children" to manyChildren,
            ),
        )
        val parsed = parseBandNode(tree)
        assertNotNull(parsed)
        fun countNodes(node: BandNode): Int = when (node) {
            is BandNode.Box -> 1 + node.children.sumOf(::countNodes)
            else -> 1
        }
        val total = countNodes(parsed!!)
        assertTrue("Total parsed BandNode count must be <= 512, was $total", total <= MAX_BAND_NODES)
        assertEquals(MAX_BAND_NODES, total)
    }
}
