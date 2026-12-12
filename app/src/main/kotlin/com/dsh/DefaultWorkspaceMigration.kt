package com.dsh

import java.io.File

/** Прежнее имя папки проекта по умолчанию (из китайской версии клиента). */
internal const val LEGACY_DEFAULT_WORKSPACE_DIR_NAME = "默认工作区"

/** Папка сессий Host внутри filesDir. */
internal const val HOST_SESSIONS_DIR = "rootfs/root/.dsh/sessions"

/**
 * Переименовать папку проекта по умолчанию со старого имени на [DEFAULT_WORKSPACE_DIR_NAME]
 * вместе с папкой её сессий в Host, чтобы история осталась при папке.
 *
 * Ничего не теряется: если новая папка уже есть, старая остаётся как обычный проект;
 * если переименовать не удалось (нет доступа к файлам), попытка повторится при следующем запуске.
 * Повторный вызов безопасен.
 *
 * @param workspaceRoot корень рабочих папок (`DSH-Workspace`).
 * @param sessionsRoot папка сессий Host (`rootfs/root/.dsh/sessions`); может не существовать.
 * @return перенесена ли папка проекта.
 */
internal fun migrateDefaultWorkspace(workspaceRoot: File, sessionsRoot: File): Boolean {
    val legacy = File(workspaceRoot, LEGACY_DEFAULT_WORKSPACE_DIR_NAME)
    val target = File(workspaceRoot, DEFAULT_WORKSPACE_DIR_NAME)
    var migratedWorkspace = false
    if (legacy.isDirectory) {
        if (target.exists() || !legacy.renameTo(target)) return false
        migratedWorkspace = true
    }
    // Даже если сам каталог проекта уже был переименован на прошлом запуске, повторяем перенос
    // оставшихся сессий legacy-каталога до полного завершения (DSH-006).
    val legacySessions = File(sessionsRoot, workspaceSessionDirName(LEGACY_DEFAULT_WORKSPACE_DIR_NAME))
    val targetSessions = File(sessionsRoot, workspaceSessionDirName(DEFAULT_WORKSPACE_DIR_NAME))
    val movedSessions = if (!legacy.exists() && legacySessions.isDirectory) {
        moveSessions(from = legacySessions, to = targetSessions)
    } else {
        false
    }
    return migratedWorkspace || movedSessions
}

/** Перенести сессии папки с проверкой результата; уже существующие на новом месте не перезаписываются. */
private fun moveSessions(from: File, to: File): Boolean {
    if (!from.isDirectory) return false
    if (!to.exists() && from.renameTo(to)) {
        return true
    }
    if (!to.exists() && !to.mkdirs()) return false
    var movedAny = false
    var allMovedOrPresent = true
    val children = from.listFiles() ?: return false
    for (session in children) {
        val dest = File(to, session.name)
        if (!dest.exists()) {
            if (session.renameTo(dest)) {
                movedAny = true
            } else {
                allMovedOrPresent = false
            }
        }
    }
    if (allMovedOrPresent && from.listFiles().isNullOrEmpty()) {
        from.delete()
    }
    return movedAny
}
