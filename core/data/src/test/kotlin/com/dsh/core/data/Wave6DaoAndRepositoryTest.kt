package com.dsh.core.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dsh.core.model.ChatFolderInfo
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.DIRECT_HOST_ID
import com.dsh.core.model.INCOGNITO_HOST_ID
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageRole
import com.dsh.core.model.SessionInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 34], application = Application::class)
class Wave6DaoAndRepositoryTest {
    private lateinit var db: DshDatabase
    private lateinit var dao: DshDao
    private lateinit var scope: CoroutineScope
    private lateinit var repo: DshRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, DshDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.dshDao()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val fakeHost = FakeHost { _, _ -> """{"result":{"ok":true,"value":{}}}""" }
        repo = DshRepository(dao, fakeHost.client, scope)
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    @Test
    fun `branches switch atomically and preserve subtrees without spawning sessions`() = runBlocking {
        repo.upsertDirectSession(SessionInfo(DIRECT_HOST_ID, "d1", "Direct chat", isDirectChat = true))
        val u1 = ChatMessage(DIRECT_HOST_ID, "d1", "u1", MessageRole.USER, "Hello", seq = 1L, createdAt = 10L)
        val a1 = ChatMessage(DIRECT_HOST_ID, "d1", "a1", MessageRole.ASSISTANT, "First answer", seq = 2L, createdAt = 20L, parentMessageId = "u1", branchIndex = 0)
        val a2 = ChatMessage(DIRECT_HOST_ID, "d1", "a2", MessageRole.ASSISTANT, "Second answer", seq = 3L, createdAt = 30L, parentMessageId = "u1", branchIndex = 1)
        repo.saveDirectMessages(listOf(u1, a1))
        repo.createBranchMessage(a2, previousSiblingIds = listOf("a1"))

        val resolvedSecond = repo.getResolvedBranchMessages(DIRECT_HOST_ID, "d1", repo.observeActiveBranchByParent(DIRECT_HOST_ID, "d1").first())
        assertEquals(listOf("u1", "a2"), resolvedSecond.map { it.message.messageId })
        assertEquals(2, resolvedSecond[1].siblingCount)
        assertEquals(1, resolvedSecond[1].branchIndex)

        repo.switchMessageBranch(DIRECT_HOST_ID, "d1", listOf("a1", "a2"), "a1")
        val resolvedFirst = repo.getResolvedBranchMessages(DIRECT_HOST_ID, "d1", repo.observeActiveBranchByParent(DIRECT_HOST_ID, "d1").first())
        assertEquals(listOf("u1", "a1"), resolvedFirst.map { it.message.messageId })
        assertEquals(0, resolvedFirst[1].branchIndex)
    }

    @Test
    fun `bookmarks and folders CRUD work and deleteFolder clears session folderId`() = runBlocking {
        repo.upsertFolder(ChatFolderInfo("f1", "Работа", "#3366FF", "work", 0, 100L))
        repo.upsertDirectSession(SessionInfo(DIRECT_HOST_ID, "s1", "Design", isDirectChat = true))
        repo.setSessionFolder(DIRECT_HOST_ID, "s1", "f1")
        repo.setSessionTags(DIRECT_HOST_ID, "s1", listOf("kotlin", "ui"))

        val sessions = repo.getDirectSessions().first()
        assertEquals("f1", sessions.single().folderId)
        assertEquals(listOf("kotlin", "ui"), sessions.single().tags)

        assertTrue(repo.toggleBookmark(DIRECT_HOST_ID, "s1", "m1", "Design", "Saved snippet", "ASSISTANT"))
        assertEquals(1, repo.getBookmarks().first().size)
        assertEquals(setOf("m1"), repo.observeSessionBookmarkIds(DIRECT_HOST_ID, "s1").first())
        assertFalse(repo.toggleBookmark(DIRECT_HOST_ID, "s1", "m1", "Design", "Saved snippet", "ASSISTANT"))
        assertEquals(0, repo.getBookmarks().first().size)

        repo.deleteFolder("f1")
        assertTrue(repo.getFolders().first().isEmpty())
        assertEquals(null, repo.getDirectSessions().first().single().folderId)
    }

    @Test
    fun `FTS4 searches Russian and English, handles operators safely, ignores incognito, and backfills`() = runBlocking {
        repo.upsertDirectSession(SessionInfo(DIRECT_HOST_ID, "s1", "Search chat", isDirectChat = true))

        // Incognito must never persist or enter FTS4:
        repo.saveDirectMessages(
            listOf(
                ChatMessage(INCOGNITO_HOST_ID, "inc1", "m-inc", MessageRole.USER, "Секретный инкогнито токен"),
            ),
        )
        assertFalse(repo.toggleBookmark(INCOGNITO_HOST_ID, "inc1", "m-inc", "Incognito", "Secret", "USER"))

        // Pre-existing unindexed messages (including Thinking + TOOL noise):
        val toolEntity = MessageEntity(
            hostId = DIRECT_HOST_ID,
            sessionId = "s1",
            messageId = "m-tool",
            role = "TOOL",
            seq = 1L,
            contentJson = MessageBlocksCodec.encode(listOf(MessageBlock.ToolResult("c1", "bash", "SECRET_TOOL_OUTPUT"))),
            createdAt = 10L,
            status = "done",
        )
        val assistantEntity = MessageEntity(
            hostId = DIRECT_HOST_ID,
            sessionId = "s1",
            messageId = "m-ans",
            role = "ASSISTANT",
            seq = 2L,
            contentJson = MessageBlocksCodec.encode(
                listOf(
                    MessageBlock.Thinking("HIDDEN_CHAIN_OF_THOUGHT"),
                    MessageBlock.Text("Архитектура базы данных SQLite на телефоне"),
                ),
            ),
            createdAt = 20L,
            status = "done",
        )
        dao.insertMessages(listOf(toolEntity, assistantEntity))
        assertEquals(0, dao.countFtsRows())

        val backfilled = repo.backfillFtsIfNeeded()
        assertEquals(1, backfilled)
        assertEquals(0, repo.backfillFtsIfNeeded())

        // Upserting same message updates FTS without duplicating rows:
        repo.saveDirectMessages(
            listOf(
                ChatMessage(
                    hostId = DIRECT_HOST_ID,
                    sessionId = "s1",
                    messageId = "m-ans",
                    role = MessageRole.ASSISTANT,
                    content = "Обновлённая архитектура базы данных Kotlin",
                    seq = 2L,
                    createdAt = 20L,
                ),
            ),
        )
        assertEquals(1, dao.countFtsRows())

        val ruResults = repo.searchOfflineMessages("архитектур AND \"базы\":* -инкогнито")
        assertEquals(1, ruResults.size)
        assertEquals("m-ans", ruResults.single().messageId)

        val enResults = repo.searchOfflineMessages("Kotlin")
        assertEquals(1, enResults.size)

        assertTrue(repo.searchOfflineMessages("инкогнито").isEmpty())
        assertTrue(repo.searchOfflineMessages("HIDDEN_CHAIN_OF_THOUGHT").isEmpty())
        assertTrue(repo.searchOfflineMessages("SECRET_TOOL_OUTPUT").isEmpty())
        assertTrue(repo.searchOfflineMessages("\" * - + ^ : NEAR").isEmpty())
    }
}
