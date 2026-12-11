package com.dsh

import com.dsh.feature.files.FileHits
import com.dsh.feature.files.FilesSearch
import com.dsh.feature.files.TextHit
import com.dsh.feature.files.TextSearch
import com.dsh.runtime.host.WorkspaceSearch

/** Быстрый поиск в экране «Файлы» поверх [WorkspaceSearch] (`rg --json` с `.gitignore` и glob-масками). */
internal class WorkspaceFilesSearch(
    private val engine: WorkspaceSearch,
    private val project: String,
) : FilesSearch {
    override fun available(): Boolean = engine.available()

    override suspend fun search(query: String, glob: String, maxLines: Int): TextSearch? {
        val result = engine.search(project = project, query = query, globSpec = glob, maxLines = maxLines) ?: return null
        return TextSearch(
            files = result.files.map { fm ->
                FileHits(
                    path = fm.path,
                    hits = fm.hits.map { h -> TextHit(h.line, h.offset, h.snippet, h.start, h.end) },
                    total = fm.total,
                )
            },
            lines = result.lines,
            capped = result.capped,
        )
    }
}
