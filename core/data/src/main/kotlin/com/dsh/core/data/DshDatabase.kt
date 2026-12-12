package com.dsh.core.data

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        SessionEntity::class,
        MessageEntity::class,
        AppSettingsEntity::class,
        BookmarkEntity::class,
        ChatFolderEntity::class,
        MessageFtsEntity::class,
    ],
    version = 6,
    exportSchema = true
)
abstract class DshDatabase : RoomDatabase() {
    abstract fun dshDao(): DshDao
}

