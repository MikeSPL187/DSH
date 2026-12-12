package com.dsh

import com.dsh.runtime.host.FileCheckpoints
import com.dsh.runtime.host.RuntimeLayout
import java.io.File

/** Точки возврата файлов открытого проекта: один [FileCheckpoints] на канонический путь папки. */
internal object ProjectCheckpoints {
    private const val MAX_CACHED_PROJECTS = 16
    private val cache = object : LinkedHashMap<String, FileCheckpoints>(MAX_CACHED_PROJECTS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FileCheckpoints>?): Boolean =
            size > MAX_CACHED_PROJECTS
    }

    private fun checkpointsRoot(layout: RuntimeLayout): File =
        runCatching { File(layout.runtimeMetaDir, "checkpoints").canonicalFile }
            .getOrDefault(File(layout.runtimeMetaDir, "checkpoints"))

    private fun cacheKey(project: File, root: File): String {
        val canonicalDir = runCatching { project.canonicalFile }.getOrDefault(project)
        return "${canonicalDir.path}\u0000${root.path}"
    }

    @Synchronized
    fun of(project: File, layout: RuntimeLayout): FileCheckpoints {
        val canonicalDir = runCatching { project.canonicalFile }.getOrDefault(project)
        val root = checkpointsRoot(layout)
        val key = "${canonicalDir.path}\u0000${root.path}"
        return cache.getOrPut(key) {
            FileCheckpoints(canonicalDir, root)
        }
    }

    /** Перенести каталог хранилища контрольных точек при переименовании проекта и сбросить кэш (DSH-020). */
    @Synchronized
    fun onProjectRenamed(oldProject: File, newProject: File, layout: RuntimeLayout): Boolean {
        val root = checkpointsRoot(layout)
        cache.remove(cacheKey(oldProject, root))
        cache.remove(cacheKey(newProject, root))
        return FileCheckpoints.moveStorage(oldProject, newProject, root)
    }
}
