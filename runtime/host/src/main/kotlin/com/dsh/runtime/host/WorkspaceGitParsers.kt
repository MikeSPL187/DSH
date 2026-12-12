package com.dsh.runtime.host

import java.io.File

/**
 * Чистые парсеры вывода `git` и планировщик отката для [WorkspaceGit].
 * Выделены для декомпозиции (<700 строк) и удобства юнит-тестирования.
 */
internal object WorkspaceGitParsers {
    const val MAX_LINES = 2_000
    const val MAX_UNTRACKED_DIFF_BYTES = 2_000_000L

    /** Потоковое чтение нового неотслеживаемого файла с лимитом байтов и строк ДО `split` (DSH-029). */
    fun readUntrackedFileDiff(file: File, maxLines: Int = MAX_LINES, maxBytes: Long = MAX_UNTRACKED_DIFF_BYTES): List<WorkspaceGit.DiffLine> {
        if (!file.isFile) return emptyList()
        val length = file.length()
        if (length == 0L) return listOf(WorkspaceGit.DiffLine.Hunk("@@ -0,0 +0,0 @@"))
        val logical = ArrayList<String>()
        var bytesRead = 0L
        var lastChar = '\u0000'
        var hasContent = false
        var truncated = false
        val sb = StringBuilder()
        val readOk = runCatching {
            file.inputStream().bufferedReader(Charsets.UTF_8).use { reader ->
                val buf = CharArray(8192)
                while (true) {
                    val n = reader.read(buf)
                    if (n <= 0) break
                    for (i in 0 until n) {
                        val ch = buf[i]
                        bytesRead += if (ch.code <= 0x7F) 1 else if (ch.code <= 0x7FF) 2 else 3
                        if (bytesRead > maxBytes) {
                            truncated = true
                            break
                        }
                        hasContent = true
                        lastChar = ch
                        if (ch == '\n') {
                            logical += sb.toString()
                            sb.setLength(0)
                            if (logical.size >= maxLines) {
                                truncated = true
                                break
                            }
                        } else {
                            sb.append(ch)
                        }
                    }
                    if (truncated) break
                }
            }
        }.isSuccess
        if (!readOk || !hasContent) return emptyList()
        if (sb.isNotEmpty() && logical.size < maxLines) {
            logical += sb.toString()
        }
        val rows = ArrayList<WorkspaceGit.DiffLine>(logical.size + 2)
        rows += WorkspaceGit.DiffLine.Hunk("@@ -0,0 +1,${logical.size} @@")
        logical.forEachIndexed { idx, line -> rows += WorkspaceGit.DiffLine.Line('+', idx + 1, line) }
        if (!truncated && lastChar != '\n') rows += WorkspaceGit.DiffLine.NoNewline('+')
        return rows
    }

    /** Разбор `log -z --format=%H%x1f%h%x1f%an%x1f%at%x1f%B`. */
    fun parseLog(raw: String): List<WorkspaceGit.Commit> = raw.split('\u0000').mapNotNull { rec ->
        val f = rec.trimStart('\n').split('\u001f', limit = 5)
        if (f.size < 5 || f[0].isBlank()) return@mapNotNull null
        val msg = f[4].trimEnd()
        val subject = msg.substringBefore('\n').trim()
        val body = if ('\n' in msg) msg.substringAfter('\n').trim('\n', ' ') else ""
        WorkspaceGit.Commit(f[0].trim(), f[1].trim(), f[2], (f[3].trim().toLongOrNull() ?: 0L) * 1000, subject, body)
    }

    /** Разбор `diff-tree --name-status -z`. */
    fun parseNameStatus(raw: String): List<Triple<String, String?, WorkspaceGit.Kind>> {
        val parts = raw.split('\u0000')
        val out = mutableListOf<Triple<String, String?, WorkspaceGit.Kind>>()
        var i = 0
        while (i < parts.size) {
            val st = parts[i]
            if (st.isEmpty() || i + 1 >= parts.size) { i++; continue }
            when (st[0]) {
                'R', 'C' -> {
                    if (i + 2 >= parts.size) break
                    out += Triple(parts[i + 2], parts[i + 1], if (st[0] == 'R') WorkspaceGit.Kind.RENAMED else WorkspaceGit.Kind.ADDED)
                    i += 3
                }
                else -> {
                    val kind = when (st[0]) {
                        'A' -> WorkspaceGit.Kind.ADDED
                        'D' -> WorkspaceGit.Kind.DELETED
                        else -> WorkspaceGit.Kind.MODIFIED
                    }
                    out += Triple(parts[i + 1], null, kind)
                    i += 2
                }
            }
        }
        return out
    }

    /** Полный разбор `status --porcelain=v1 -z`, включая `oldPath` для `R`/`C` и intent-to-add (` A`). */
    fun parsePorcelainEntries(raw: String): List<WorkspaceGit.PorcelainEntry> {
        val parts = raw.split('\u0000')
        val out = mutableListOf<WorkspaceGit.PorcelainEntry>()
        var i = 0
        while (i < parts.size) {
            val entry = parts[i]
            if (entry.length < 4) { i++; continue }
            val x = entry[0]
            val y = entry[1]
            val path = entry.substring(3)
            val oldPath = if ((x == 'R' || x == 'C') && i + 1 < parts.size) parts[i + 1] else null
            val kind = when {
                x == 'R' -> WorkspaceGit.Kind.RENAMED
                x == '?' || x == 'A' || y == 'A' || x == 'C' -> WorkspaceGit.Kind.ADDED
                x == 'D' || y == 'D' -> WorkspaceGit.Kind.DELETED
                else -> WorkspaceGit.Kind.MODIFIED
            }
            out += WorkspaceGit.PorcelainEntry(path = path, oldPath = oldPath, x = x, y = y, kind = kind)
            i += if (x == 'R' || x == 'C') 2 else 1
        }
        return out
    }

    /** Спланировать безопасный откат изменения (`R`, `C`, `intent-to-add`, `A`, `M`, `D`). */
    fun planRevert(
        change: WorkspaceGit.Change,
        live: WorkspaceGit.PorcelainEntry?,
        hasHead: Boolean,
        pathInHead: Boolean,
    ): WorkspaceGit.RevertPlan {
        val isRename = live?.x == 'R' || change.kind == WorkspaceGit.Kind.RENAMED
        if (isRename) {
            val oldPath = live?.oldPath?.takeIf { it.isNotBlank() } ?: change.oldPath?.takeIf { it.isNotBlank() }
            if (!hasHead || oldPath == null) {
                return WorkspaceGit.RevertPlan(WorkspaceGit.RevertStrategy.FAIL, change.path)
            }
            return WorkspaceGit.RevertPlan(
                strategy = WorkspaceGit.RevertStrategy.RENAME_RESTORE_OLD,
                targetPath = change.path,
                oldPath = oldPath,
                restoreTargetFromHead = pathInHead,
            )
        }
        val isCopied = live?.x == 'C'
        val isIntentToAdd = live != null && live.x == ' ' && live.y == 'A'
        val isAdded = live?.x == '?' || live?.x == 'A' || change.kind == WorkspaceGit.Kind.ADDED
        if (isCopied || isIntentToAdd || isAdded) {
            return WorkspaceGit.RevertPlan(
                strategy = WorkspaceGit.RevertStrategy.UNSTAGE_AND_DELETE_OR_RESTORE,
                targetPath = change.path,
                restoreTargetFromHead = pathInHead,
            )
        }
        if (!hasHead) {
            return WorkspaceGit.RevertPlan(WorkspaceGit.RevertStrategy.FAIL, change.path)
        }
        return WorkspaceGit.RevertPlan(
            strategy = WorkspaceGit.RevertStrategy.RESTORE_FROM_HEAD,
            targetPath = change.path,
            restoreTargetFromHead = true,
        )
    }

    /** Разбор `diff --numstat -z`: `limit = 3` сохраняет имена файлов с символом табуляции (DSH-033). */
    fun parseNumstat(raw: String): Map<String, Pair<Int, Int>> {
        val parts = raw.split('\u0000')
        val out = mutableMapOf<String, Pair<Int, Int>>()
        var i = 0
        while (i < parts.size) {
            val cols = parts[i].split('\t', limit = 3)
            if (cols.size < 3) { i++; continue }
            val added = cols[0].toIntOrNull() ?: -1
            val deleted = cols[1].toIntOrNull() ?: -1
            if (cols[2].isEmpty() && i + 2 < parts.size) {
                out[parts[i + 2]] = added to deleted
                i += 3
            } else {
                out[cols[2]] = added to deleted
                i++
            }
        }
        return out
    }

    /** Выделить пути, которые имеют изменения в индексе. */
    fun parseStagedPaths(raw: String): Set<String> {
        val parts = raw.split('\u0000')
        val out = LinkedHashSet<String>()
        var i = 0
        while (i < parts.size) {
            val entry = parts[i]
            if (entry.length < 4) { i++; continue }
            val x = entry[0]
            val path = entry.substring(3)
            if (x != ' ' && x != '?' && x != '!') out += path
            i += if (x == 'R' || x == 'C') 2 else 1
        }
        return out
    }

    /** Разбор `git worktree list --porcelain`. */
    fun parseWorktreePorcelain(raw: String): List<WorkspaceGit.WorktreeInfo> {
        val blocks = raw.replace("\r\n", "\n").split("\n\n").filter { it.isNotBlank() }
        val result = mutableListOf<WorkspaceGit.WorktreeInfo>()
        blocks.forEachIndexed { idx, block ->
            var path = ""
            var head = ""
            var branch = ""
            var bare = false
            var detached = false
            for (line in block.lines()) {
                when {
                    line.startsWith("worktree ") -> path = line.removePrefix("worktree ").trim()
                    line.startsWith("HEAD ") -> head = line.removePrefix("HEAD ").trim()
                    line.startsWith("branch ") -> branch = line.removePrefix("branch ").trim().removePrefix("refs/heads/")
                    line == "bare" -> bare = true
                    line == "detached" -> detached = true
                }
            }
            if (path.isNotEmpty()) {
                result += WorkspaceGit.WorktreeInfo(
                    path = path,
                    branch = branch.ifEmpty { if (detached) head.take(7) else "" },
                    head = head,
                    bare = bare,
                    detached = detached,
                    main = idx == 0,
                )
            }
        }
        return result
    }

    /** Собрать валидный unified-патч одного ханка для `git apply --cached --unidiff-zero -`. */
    fun buildHunkPatch(path: String, hunk: List<WorkspaceGit.DiffLine>): String {
        val header = hunk.firstOrNull() as? WorkspaceGit.DiffLine.Hunk ?: return ""
        return buildString {
            append("--- a/").append(path).append('\n')
            append("+++ b/").append(path).append('\n')
            append(header.text).append('\n')
            for (row in hunk.drop(1)) {
                when (row) {
                    is WorkspaceGit.DiffLine.Line -> append(row.sign).append(row.text).append('\n')
                    is WorkspaceGit.DiffLine.NoNewline -> append("\\ No newline at end of file\n")
                    is WorkspaceGit.DiffLine.Hunk -> Unit
                }
            }
        }
    }

    /** Разбор единого диффа в строки с номерами и маркерами отсутствия финального перевода строки. */
    fun parseUnified(raw: String): List<WorkspaceGit.DiffLine> {
        val out = mutableListOf<WorkspaceGit.DiffLine>()
        var old = 0
        var new = 0
        var inHunk = false
        var lastSign = ' '
        val header = Regex("^@@ -(\\d+)(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@.*")
        for (line in raw.lines()) {
            val m = header.matchEntire(line)
            when {
                m != null -> {
                    old = m.groupValues[1].toInt()
                    new = m.groupValues[2].toInt()
                    inHunk = true
                    lastSign = ' '
                    out += WorkspaceGit.DiffLine.Hunk(line)
                }
                !inHunk -> Unit
                line.startsWith("+") -> { lastSign = '+'; out += WorkspaceGit.DiffLine.Line('+', new++, line.substring(1)) }
                line.startsWith("-") -> { lastSign = '-'; out += WorkspaceGit.DiffLine.Line('-', old++, line.substring(1)) }
                line.startsWith(" ") -> { lastSign = ' '; out += WorkspaceGit.DiffLine.Line(' ', new, line.substring(1)); old++; new++ }
                line.startsWith("\\") -> out += WorkspaceGit.DiffLine.NoNewline(lastSign)
            }
        }
        return out.take(MAX_LINES)
    }
}
