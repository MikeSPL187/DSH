package com.dsh.core.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Явные миграции Room: при изменении сущностей поднять version в [DshDatabase], добавить
 * `MIGRATION_n_(n+1)` сюда и закоммитить новую схему из `core/data/schemas/`.
 * Данные пользователя (сессии, сообщения, настройки) миграции не теряют — см. DshMigrationTest.
 */
object DshMigrations {

    /** v2 → v3: переключатели уведомлений и подключение к удалённому Host. */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `notificationsEnabled` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `notifyOnTurnComplete` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `notifyOnError` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `remoteHostUrl` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `remoteHostToken` TEXT NOT NULL DEFAULT ''")
        }
    }

    /** v3 → v4: удалены таблицы, которые приложение не читало (hosts, drafts, approvals, surface_catalog). */
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (table in listOf("hosts", "drafts", "approvals", "surface_catalog")) db.execSQL("DROP TABLE IF EXISTS `$table`")
        }
    }

    /** v4 → v5: составные индексы для сортировки сессий, окна сообщений и превью последнего ответа. */
    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_hostId_sessionId_createdAt_seq` ON `messages` (`hostId`, `sessionId`, `createdAt`, `seq`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_hostId_role_sessionId_createdAt_seq` ON `messages` (`hostId`, `role`, `sessionId`, `createdAt`, `seq`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sessions_hostId_pinned_updatedAt` ON `sessions` (`hostId`, `pinned`, `updatedAt`)")
        }
    }

    /** v5 → v6: папки, теги, прямые сессии, ветвление, цитирование, закладки и оффлайн FTS4-поиск. */
    val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `sessions` ADD COLUMN `folderId` TEXT")
            db.execSQL("ALTER TABLE `sessions` ADD COLUMN `tagsJson` TEXT NOT NULL DEFAULT '[]'")
            db.execSQL("ALTER TABLE `sessions` ADD COLUMN `isDirectChat` INTEGER NOT NULL DEFAULT 0")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_sessions_hostId_folderId_updatedAt` " +
                    "ON `sessions` (`hostId`, `folderId`, `updatedAt`)",
            )

            db.execSQL("ALTER TABLE `messages` ADD COLUMN `parentMessageId` TEXT")
            db.execSQL("ALTER TABLE `messages` ADD COLUMN `branchIndex` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `messages` ADD COLUMN `isActiveBranch` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE `messages` ADD COLUMN `quoteJson` TEXT")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_messages_hostId_sessionId_parentMessageId_branchIndex` " +
                    "ON `messages` (`hostId`, `sessionId`, `parentMessageId`, `branchIndex`)",
            )

            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `bookmarks` (" +
                    "`hostId` TEXT NOT NULL, " +
                    "`sessionId` TEXT NOT NULL, " +
                    "`messageId` TEXT NOT NULL, " +
                    "`sessionTitle` TEXT NOT NULL, " +
                    "`excerpt` TEXT NOT NULL, " +
                    "`role` TEXT NOT NULL, " +
                    "`createdAt` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`hostId`, `sessionId`, `messageId`))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_bookmarks_createdAt` ON `bookmarks` (`createdAt`)")

            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `chat_folders` (" +
                    "`id` TEXT NOT NULL, " +
                    "`name` TEXT NOT NULL, " +
                    "`colorHex` TEXT NOT NULL DEFAULT '', " +
                    "`iconName` TEXT NOT NULL DEFAULT 'folder', " +
                    "`sortOrder` INTEGER NOT NULL DEFAULT 0, " +
                    "`createdAt` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`id`))",
            )

            db.execSQL(
                "CREATE VIRTUAL TABLE IF NOT EXISTS `messages_fts` USING FTS4(" +
                    "`hostId` TEXT NOT NULL, " +
                    "`sessionId` TEXT NOT NULL, " +
                    "`messageId` TEXT NOT NULL, " +
                    "`role` TEXT NOT NULL, " +
                    "`plainText` TEXT NOT NULL, " +
                    "tokenize=unicode61, " +
                    "notindexed=`hostId`, " +
                    "notindexed=`sessionId`, " +
                    "notindexed=`messageId`, " +
                    "notindexed=`role`)",
            )

            db.execSQL(CREATE_MESSAGES_FTS_DELETE_TRIGGER_SQL)
        }
    }

    /** v6 → v7: покрывающий суффикс `messageId` в составных индексах `messages` (без temp B-tree при сортировке, OPT-26). */
    val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("DROP INDEX IF EXISTS `index_messages_hostId_sessionId_createdAt_seq`")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_messages_hostId_sessionId_createdAt_seq` " +
                    "ON `messages` (`hostId`, `sessionId`, `createdAt`, `seq`, `messageId`)",
            )
            db.execSQL("DROP INDEX IF EXISTS `index_messages_hostId_role_sessionId_createdAt_seq`")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_messages_hostId_role_sessionId_createdAt_seq` " +
                    "ON `messages` (`hostId`, `role`, `sessionId`, `createdAt`, `seq`, `messageId`)",
            )
        }
    }

    const val CREATE_MESSAGES_FTS_DELETE_TRIGGER_SQL =
        "CREATE TRIGGER IF NOT EXISTS `trg_messages_ad_fts` " +
            "AFTER DELETE ON `messages` BEGIN " +
            "DELETE FROM `messages_fts` " +
            "WHERE `hostId` = old.`hostId` AND `sessionId` = old.`sessionId` AND `messageId` = old.`messageId`; " +
            "END"

    val ALL: Array<Migration> = arrayOf(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
}
