package com.dsh.core.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageRole
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Аудит F-03/N-13: обновление с базы версии 2 не должно терять историю.
 * База v2 создаётся по схеме релиза до MIGRATION_2_3 (без пяти новых колонок
 * app_settings), затем открывается текущим Room; Room сверяет итоговую схему с сущностями.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DshMigrationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun createV2(name: String) {
        val file = context.getDatabasePath(name).apply { parentFile?.mkdirs(); delete() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `hosts` (`id` TEXT NOT NULL, `kind` TEXT NOT NULL, `name` TEXT NOT NULL, `baseUrl` TEXT, `tlsFingerprint` TEXT, `deviceId` TEXT, `status` TEXT, `lastSeenAt` INTEGER, `sortOrder` INTEGER, PRIMARY KEY(`id`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `sessions` (`hostId` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `title` TEXT, `workspacePath` TEXT, `status` TEXT, `updatedAt` INTEGER, `lastSeq` INTEGER, `archived` INTEGER NOT NULL, `pinned` INTEGER NOT NULL, `model` TEXT, `permissionPreset` TEXT, PRIMARY KEY(`hostId`, `sessionId`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `messages` (`hostId` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `messageId` TEXT NOT NULL, `role` TEXT, `seq` INTEGER, `contentJson` TEXT, `createdAt` INTEGER, `status` TEXT, PRIMARY KEY(`hostId`, `sessionId`, `messageId`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `drafts` (`hostId` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `text` TEXT, `attachmentsJson` TEXT, `updatedAt` INTEGER, PRIMARY KEY(`hostId`, `sessionId`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `approvals` (`hostId` TEXT NOT NULL, `approvalId` TEXT NOT NULL, `sessionId` TEXT, `payloadJson` TEXT, `state` TEXT, `createdAt` INTEGER, PRIMARY KEY(`hostId`, `approvalId`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `surface_catalog` (`clientId` TEXT NOT NULL, `pluginId` TEXT NOT NULL, `slot` TEXT NOT NULL, `title` TEXT, `kind` TEXT, `orderHint` INTEGER, `capabilitiesJson` TEXT, `updatedAt` INTEGER, PRIMARY KEY(`clientId`, `pluginId`, `slot`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `app_settings` (`id` TEXT NOT NULL, `defaultModel` TEXT NOT NULL, `defaultReasoningLevel` TEXT NOT NULL, `idleStopMinutes` INTEGER NOT NULL, `keepAliveOnTask` INTEGER NOT NULL, `autoBootRecovery` INTEGER NOT NULL, `highRiskConfirm` INTEGER NOT NULL, `showCodingView` INTEGER NOT NULL, `transcriptView` TEXT NOT NULL, `enableSoundNotice` INTEGER NOT NULL, `workspacePath` TEXT NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("INSERT INTO sessions VALUES ('local-host','s1','Важная сессия','/w','idle',1,7,0,1,'deepseek-chat','workspace-write')")
            db.execSQL("INSERT INTO messages VALUES ('local-host','s1','m1','USER',1,'Привет',1,NULL)")
            db.execSQL("INSERT INTO app_settings VALUES ('default','deepseek-chat','high',7,1,0,1,1,'detailed',1,'/storage/w')")
            db.version = 2
        }
    }

    @Test
    fun migratesV2DatabaseWithoutLosingData() = runBlocking {
        val name = "migration-test.db"
        createV2(name)
        val db = Room.databaseBuilder(context, DshDatabase::class.java, name)
            .addMigrations(*DshMigrations.ALL)
            .build()
        try {
            val dao = db.dshDao()
            val messages = dao.getMessages("local-host", "s1").first()
            assertEquals(listOf("Привет"), messages.map { it.contentJson })
            // v3 → v4: таблицы, которые приложение не читало, удалены.
            val tables = db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type='table'").use { c ->
                generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList()
            }
            assertTrue(tables.none { it in setOf("hosts", "drafts", "approvals", "surface_catalog") })
            val settings = dao.getAppSettings().first()
            assertNotNull(settings)
            assertEquals(7, settings!!.idleStopMinutes)
            assertEquals("detailed", settings.transcriptView)
            assertTrue("new columns get their defaults", settings.notificationsEnabled && settings.notifyOnError)
            assertEquals("", settings.remoteHostUrl)
            assertCompositeIndexesPresent(db)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    private fun createV4(name: String) {
        val file = context.getDatabasePath(name).apply { parentFile?.mkdirs(); delete() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `sessions` (`hostId` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `title` TEXT, `workspacePath` TEXT, `status` TEXT, `updatedAt` INTEGER, `lastSeq` INTEGER, `archived` INTEGER NOT NULL, `pinned` INTEGER NOT NULL, `model` TEXT, `permissionPreset` TEXT, PRIMARY KEY(`hostId`, `sessionId`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `messages` (`hostId` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `messageId` TEXT NOT NULL, `role` TEXT, `seq` INTEGER, `contentJson` TEXT, `createdAt` INTEGER, `status` TEXT, PRIMARY KEY(`hostId`, `sessionId`, `messageId`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `app_settings` (`id` TEXT NOT NULL, `defaultModel` TEXT NOT NULL, `defaultReasoningLevel` TEXT NOT NULL, `idleStopMinutes` INTEGER NOT NULL, `keepAliveOnTask` INTEGER NOT NULL, `autoBootRecovery` INTEGER NOT NULL, `highRiskConfirm` INTEGER NOT NULL, `showCodingView` INTEGER NOT NULL, `transcriptView` TEXT NOT NULL, `enableSoundNotice` INTEGER NOT NULL, `notificationsEnabled` INTEGER NOT NULL, `notifyOnTurnComplete` INTEGER NOT NULL, `notifyOnError` INTEGER NOT NULL, `remoteHostUrl` TEXT NOT NULL, `remoteHostToken` TEXT NOT NULL, `workspacePath` TEXT NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("INSERT INTO sessions VALUES ('local-host','s1','V4 сессия','/w','idle',100,2,0,1,'deepseek-chat','workspace-write')")
            db.execSQL("INSERT INTO messages VALUES ('local-host','s1','m1','USER',1,'Запрос',100,'done')")
            db.execSQL("INSERT INTO messages VALUES ('local-host','s1','m2','ASSISTANT',2,'Ответ',200,'done')")
            db.execSQL("INSERT INTO app_settings VALUES ('default','deepseek-chat','high',10,1,1,1,1,'compact',0,1,1,1,'https://h','tok','/w')")
            db.version = 4
        }
    }

    private fun assertCompositeIndexesPresent(db: DshDatabase) {
        val indexes = db.openHelper.readableDatabase
            .query("SELECT name FROM sqlite_master WHERE type='index'")
            .use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toSet() }
        assertTrue(
            "missing sessions index, found: $indexes",
            "index_sessions_hostId_pinned_updatedAt" in indexes,
        )
        assertTrue(
            "missing messages session index, found: $indexes",
            "index_messages_hostId_sessionId_createdAt_seq" in indexes,
        )
        assertTrue(
            "missing messages role index, found: $indexes",
            "index_messages_hostId_role_sessionId_createdAt_seq" in indexes,
        )
    }

    private fun explainPlan(db: DshDatabase, sql: String): String =
        db.openHelper.readableDatabase.query("EXPLAIN QUERY PLAN $sql").use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(c.getString(c.columnCount - 1))
                }
            }.joinToString("\n")
        }

    @Test
    fun migratesV4DatabaseToV5WithIndexesAndQueryPlans() = runBlocking {
        val name = "migration-v4-v5-test.db"
        createV4(name)
        val db = Room.databaseBuilder(context, DshDatabase::class.java, name)
            .addMigrations(*DshMigrations.ALL)
            .build()
        try {
            val dao = db.dshDao()
            val messages = dao.getMessages("local-host", "s1").first()
            assertEquals(listOf("Запрос", "Ответ"), messages.map { it.contentJson })
            val previews = dao.lastAssistantMessages("local-host").first()
            assertEquals(listOf(SessionPreviewRow("s1", "Ответ")), previews)
            assertCompositeIndexesPresent(db)

            val sessionsPlan = explainPlan(
                db,
                "SELECT * FROM sessions WHERE hostId = 'local-host' ORDER BY pinned DESC, updatedAt DESC",
            )
            assertTrue("expected sessions index in plan:\n$sessionsPlan", sessionsPlan.contains("index_sessions_hostId_pinned_updatedAt"))

            val messagesPlan = explainPlan(
                db,
                "SELECT * FROM messages WHERE hostId = 'local-host' AND sessionId = 's1' ORDER BY createdAt DESC, seq DESC, messageId DESC LIMIT 100",
            )
            assertTrue("expected messages index in plan:\n$messagesPlan", messagesPlan.contains("index_messages_hostId_sessionId_createdAt_seq"))

            val previewPlan = explainPlan(
                db,
                "SELECT sessionId, MAX(createdAt) FROM messages WHERE hostId = 'local-host' AND role = 'ASSISTANT' GROUP BY sessionId",
            )
            assertTrue("expected role index in plan:\n$previewPlan", previewPlan.contains("index_messages_hostId_role_sessionId_createdAt_seq"))
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    private fun createV5(name: String) {
        val file = context.getDatabasePath(name).apply { parentFile?.mkdirs(); delete() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `sessions` (`hostId` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `title` TEXT, `workspacePath` TEXT, `status` TEXT, `updatedAt` INTEGER, `lastSeq` INTEGER, `archived` INTEGER NOT NULL, `pinned` INTEGER NOT NULL, `model` TEXT, `permissionPreset` TEXT, PRIMARY KEY(`hostId`, `sessionId`))")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sessions_hostId_pinned_updatedAt` ON `sessions` (`hostId`, `pinned`, `updatedAt`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `messages` (`hostId` TEXT NOT NULL, `sessionId` TEXT NOT NULL, `messageId` TEXT NOT NULL, `role` TEXT, `seq` INTEGER, `contentJson` TEXT, `createdAt` INTEGER, `status` TEXT, PRIMARY KEY(`hostId`, `sessionId`, `messageId`))")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_hostId_sessionId_createdAt_seq` ON `messages` (`hostId`, `sessionId`, `createdAt`, `seq`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_hostId_role_sessionId_createdAt_seq` ON `messages` (`hostId`, `role`, `sessionId`, `createdAt`, `seq`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `app_settings` (`id` TEXT NOT NULL, `defaultModel` TEXT NOT NULL, `defaultReasoningLevel` TEXT NOT NULL, `idleStopMinutes` INTEGER NOT NULL, `keepAliveOnTask` INTEGER NOT NULL, `autoBootRecovery` INTEGER NOT NULL, `highRiskConfirm` INTEGER NOT NULL, `showCodingView` INTEGER NOT NULL, `transcriptView` TEXT NOT NULL, `enableSoundNotice` INTEGER NOT NULL, `notificationsEnabled` INTEGER NOT NULL, `notifyOnTurnComplete` INTEGER NOT NULL, `notifyOnError` INTEGER NOT NULL, `remoteHostUrl` TEXT NOT NULL, `remoteHostToken` TEXT NOT NULL, `workspacePath` TEXT NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("INSERT INTO sessions VALUES ('local-host','s1','Миграция V5','/w','idle',500,3,0,1,'deepseek-chat','workspace-write')")
            db.execSQL("INSERT INTO messages VALUES ('local-host','s1','m1','USER',1,'Старый вопрос о кириллице',100,'done')")
            db.execSQL("INSERT INTO messages VALUES ('local-host','s1','m2','ASSISTANT',2,'Старый ответ про Android',200,'done')")
            db.execSQL("INSERT INTO app_settings VALUES ('default','deepseek-chat','high',10,1,1,1,1,'compact',0,1,1,1,'https://h','tok','/w')")
            db.version = 5
        }
    }

    @Test
    @Config(sdk = [26, 34])
    fun migratesV5DatabaseToV6WithBookmarksFoldersAndFts4() = runBlocking {
        val name = "migration-v5-v6-test.db"
        createV5(name)
        val db = Room.databaseBuilder(context, DshDatabase::class.java, name)
            .addMigrations(*DshMigrations.ALL)
            .build()
        try {
            val dao = db.dshDao()
            val sessions = dao.getSessionsForHost("local-host").first()
            assertEquals(1, sessions.size)
            assertEquals(null, sessions[0].folderId)
            assertEquals("[]", sessions[0].tagsJson)
            assertEquals(0, sessions[0].isDirectChat)

            val msgs = dao.getMessages("local-host", "s1").first()
            assertEquals(listOf("m1", "m2"), msgs.map { it.messageId })
            assertTrue(msgs.all { it.parentMessageId == null && it.branchIndex == 0 && it.isActiveBranch == 1 })

            val objects = db.openHelper.readableDatabase
                .query("SELECT type, name FROM sqlite_master WHERE type IN ('table','trigger')")
                .use { c -> generateSequence { if (c.moveToNext()) c.getString(0) to c.getString(1) else null }.toSet() }
            assertTrue(("table" to "bookmarks") in objects)
            assertTrue(("table" to "chat_folders") in objects)
            assertTrue(("table" to "messages_fts") in objects)
            assertTrue(("trigger" to "trg_messages_ad_fts") in objects)

            val m3 = MessageEntity(
                hostId = "local-host",
                sessionId = "s1",
                messageId = "m3",
                role = "ASSISTANT",
                seq = 3L,
                contentJson = MessageBlocksCodec.encode(listOf(com.dsh.core.model.MessageBlock.Text("Документация по Room FTS4"))),
                createdAt = 300L,
                status = "done",
            )
            val fts3 = MessageFtsEntity("local-host", "s1", "m3", "ASSISTANT", "Документация по Room FTS4")
            dao.upsertMessagesWithFts(listOf(m3), listOf(fts3))

            val ruHits = dao.searchMessagesFts("\"Документация\"*")
            assertEquals(1, ruHits.size)
            assertEquals("m3", ruHits[0].messageId)
            assertTrue(ruHits[0].snippet.contains("\uE000Документация\uE001"))

            val enHits = dao.searchMessagesFts("\"FTS4\"*")
            assertEquals(1, enHits.size)

            // Deleting m1 and m2 via trim (keep = 1 keeps newest m3) or orphan delete:
            // Insert an orphan message into another session and delete it via deleteOrphanMessages to verify trg_messages_ad_fts:
            val orphan = MessageEntity("local-host", "missing", "mo1", "USER", 1L, "Orphan text", 10L, "done")
            dao.upsertMessagesWithFts(listOf(orphan), listOf(MessageFtsEntity("local-host", "missing", "mo1", "USER", "OrphanCleanupTarget")))
            assertEquals(1, dao.searchMessagesFts("\"OrphanCleanupTarget\"*").size)
            dao.deleteOrphanMessages()
            assertEquals(0, dao.searchMessagesFts("\"OrphanCleanupTarget\"*").size)
            // v6 -> v7: покрывающий суффикс messageId в составных индексах messages.
            val msgIdxCols = indexColumns(db, "index_messages_hostId_sessionId_createdAt_seq")
            assertEquals(listOf("hostId", "sessionId", "createdAt", "seq", "messageId"), msgIdxCols)
            val roleIdxCols = indexColumns(db, "index_messages_hostId_role_sessionId_createdAt_seq")
            assertEquals(listOf("hostId", "role", "sessionId", "createdAt", "seq", "messageId"), roleIdxCols)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    private fun indexColumns(db: DshDatabase, indexName: String): List<String> =
        db.openHelper.readableDatabase.query("PRAGMA index_info(`$indexName`)").use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(c.getString(2))
                }
            }
        }
}
