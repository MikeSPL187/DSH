package com.dsh

import com.dsh.runtime.host.FileCheckpoints
import com.dsh.runtime.host.RuntimeLayout
import java.io.File

/** Точки возврата файлов открытого проекта: один [FileCheckpoints] на канонический путь папки (в нём блокировки снимков). */
internal object ProjectCheckpoints {
    private const val MAX_CACHED_PROJECTS = 16
    private val cache = object : LinkedHashMap<String, FileCheckpoints>(MAX_CACHED_PROJECTS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FileCheckpoints>?): Boolean =
            size > MAX_CACHED_PROJECTS
    }

    @Synchronized
    fun of(project: File, layout: RuntimeLayout): FileCheckpoints {
        val canonicalDir = runCatching { project.canonicalFile }.getOrDefault(project)
        val checkpointsRoot = runCatching { File(layout.runtimeMetaDir, "checkpoints").canonicalFile }
            .getOrDefault(File(layout.runtimeMetaDir, "checkpoints"))
        val key = "${canonicalDir.path}\u0000${checkpointsRoot.path}"
        return cache.getOrPut(key) {
            FileCheckpoints(canonicalDir, checkpointsRoot)
        }
    }
}
