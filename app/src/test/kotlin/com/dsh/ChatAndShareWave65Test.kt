package com.dsh

import com.dsh.core.model.AppSettings
import com.dsh.core.model.ModelItem
import com.dsh.core.model.ModelProviderGroup
import com.dsh.core.model.RunStatus
import com.dsh.core.protocol.RemoteEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Регрессионные тесты Wave 6.5.5 для ChatRunJournal, AttachmentImporter, IncomingShare, ChatModelSelection и AppUiState. */
class ChatAndShareWave65Test {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `journal recovers valid items from partially corrupt array (DSH-144)`() {
        val file = File(tmp.root, "journal.json")
        val validItem = """{"text":"hi","prompt":"hi","images":[],"model":{"modelId":"m1","providerId":"p1"},"id":"req-1","hostId":"local-host","sessionId":"s1","status":"FAILED"}"""
        val brokenItem = """{"text":123,"broken":true}"""
        file.writeText("[$validItem,$brokenItem]")

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val journal = ChatRunJournal(file, scope)
            assertEquals(1, journal.records.value.size)
            assertEquals("req-1", journal.records.value.single().id)
            assertTrue(tmp.root.listFiles().orEmpty().any { it.name.startsWith("journal.json.corrupt-") })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `reconcileRecovery promotes only one running request and keeps queued requests queued (DSH-145, DSH-146)`() {
        val file = File(tmp.root, "journal-rec.json")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val journal = ChatRunJournal(file, scope)
            val base = SavedPrompt("a", "a", emptyList(), ModelChoice("m", "p"), id = "r1", hostId = "h1", sessionId = "s1", status = RunStatus.RUNNING, submissionOrder = 1)
            val queued = SavedPrompt("b", "b", emptyList(), ModelChoice("m", "p"), id = "r2", hostId = "h1", sessionId = "s1", status = RunStatus.QUEUED, submissionOrder = 2)
            journal.put(base)
            journal.put(queued)

            // Перезагрузка: обе записи попадают в recovering.
            val reloaded = ChatRunJournal(file, scope)
            reloaded.onEvent("h1", RemoteEvent.SessionSnapshot("s1"))
            reloaded.onEvent("h1", RemoteEvent.SessionCatalog(setOf("s1")))
            val byId = reloaded.records.value.associateBy { it.id }
            assertEquals(RunStatus.RUNNING, byId["r1"]?.status)
            assertEquals(RunStatus.QUEUED, byId["r2"]?.status)

            // MessageDelta попадает только в RUNNING-запись r1, а не в QUEUED r2.
            reloaded.onEvent("h1", RemoteEvent.MessageDelta("s1", "hello"))
            assertEquals("hello", reloaded.records.value.first { it.id == "r1" }.partial)
            assertEquals("", reloaded.records.value.first { it.id == "r2" }.partial)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `uniqueFile reserves distinct paths atomically (DSH-024)`() {
        val dir = File(tmp.root, "att").apply { mkdirs() }
        val first = AttachmentImporter.uniqueFile(dir, "photo.png")
        val second = AttachmentImporter.uniqueFile(dir, "photo.png")
        assertNotEquals(first.name, second.name)
        assertTrue(first.isFile)
        assertTrue(second.isFile)
    }

    @Test
    fun `resolveAttachmentFile prefers localPath and project directory over workspace root (DSH-143)`() {
        val root = File(tmp.root, "ws").apply { mkdirs() }
        val rootAtt = File(root, "attachments/pic.png").apply { parentFile?.mkdirs(); writeText("root") }
        val projAtt = File(root, "projA/attachments/pic.png").apply { parentFile?.mkdirs(); writeText("projA") }
        val resolved = resolveAttachmentFile("attachments/pic.png", root, "projA")
        assertEquals(projAtt.canonicalPath, resolved.canonicalPath)
        assertNotEquals(rootAtt.canonicalPath, resolved.canonicalPath)
    }

    @Test
    fun `IncomingShare queues concurrent shares without dropping earlier ones (DSH-139)`() {
        IncomingShare.clearAll()
        val first = Incoming(Incoming.Target.NEW_CHAT, text = "first")
        val second = Incoming(Incoming.Target.NEW_CHAT, text = "second")
        IncomingShare.enqueue(first)
        IncomingShare.enqueue(second)
        assertEquals(2, IncomingShare.pendingQueue.value.size)
        IncomingShare.consume(first)
        assertEquals(listOf(second), IncomingShare.pendingQueue.value)
        assertEquals(second, IncomingShare.pending.value)
        IncomingShare.consume(second)
        assertTrue(IncomingShare.pendingQueue.value.isEmpty())
    }

    @Test
    fun `resolveModelEntry disambiguates same-named models across providers (DSH-167)`() {
        val groups = listOf(
            ModelProviderGroup(id = "provA", name = "Provider A", models = listOf(ModelItem(id = "alpha", name = "Shared"))),
            ModelProviderGroup(id = "provB", name = "Provider B", models = listOf(ModelItem(id = "beta", name = "Shared"))),
        )
        val pickedB = resolveModelEntry(groups, preferredProviderId = "provB", preferredModelId = "beta", preferredName = "Shared")
        assertNotNull(pickedB)
        assertEquals("provB", pickedB!!.first.id)
        assertEquals("beta", pickedB.second.id)
    }

    @Test
    fun `manual switch to another session rotates pendingChatId (DSH-171)`() {
        val ui = AppUiState(AppSettings(), tmp.root, false)
        val initialPending = ui.pendingChatId
        ui.selectedSessionId = "existing-session-2"
        assertNotEquals(initialPending, ui.pendingChatId)
    }
}
