package com.dsh

import com.dsh.core.model.ChameleonPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Определяет, является ли выбранная папка проекта кодовым репозиторием (для политики «Хамелеон»).
 * Все проверки ФС выполняются строго на [Dispatchers.IO].
 */
object WorkspaceDetector {
    suspend fun isCodingWorkspace(dir: File?): Boolean = withContext(Dispatchers.IO) {
        isCodingWorkspaceSync(dir)
    }

    internal fun isCodingWorkspaceSync(dir: File?): Boolean {
        if (dir == null || !dir.isDirectory) return false
        for (marker in ChameleonPolicy.CODING_MARKERS) {
            if (File(dir, marker).exists()) return true
        }
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return false
        return children.any { child ->
            child.isFile && child.name.substringAfterLast('.', "").lowercase() in CODE_EXTENSIONS
        }
    }

    private val CODE_EXTENSIONS = setOf(
        "kt", "kts", "java", "py", "ts", "tsx", "js", "jsx", "rs", "go",
        "c", "cpp", "h", "hpp", "cs", "rb", "php", "swift", "dart", "sh",
    )
}
