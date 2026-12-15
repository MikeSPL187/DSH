package com.dsh.runtime.host

import java.io.File

/**
 * Чистые парсеры вывода `git` и планировщик отката для [WorkspaceGit].
 * Выделены для декомпозиции (<700 строк) и удобства юнит-тестирования.
 */
internal object WorkspaceGitParsers {
    const val MAX_LINES = 2_000
    const val MAX_UNTRACKED_DIFF_BYTES = 2_000_000L
    const val MAX_SINGLE_LINE_CHARS = 4_096
    private const val BINARY_SNIFF_BYTES = 8 * 1024

    /** Итог разбора `git status --porcelain=v2 --branch -z -uall` за один запуск `git` (`OPT-11`). */
    data class PorcelainV2Status(
        val branch: String,
        val hasHead: Boolean,
        val entries: List<WorkspaceGit.PorcelainEntry>,
        val stagedPaths: Set<String>,
        val hasTrackedChanges: Boolean,
        val conflictedPaths: Set<String> = emptySet(),
    )

    /** Проверить первые 8 KiB файла на NUL-байт (бинарный файл). */
    fun isBinaryFile(file: File): Boolean = runCatching {
        if (!file.isFile) return@runCatching false
        file.inputStream().use { input ->
            val buf = ByteArray(BINARY_SNIFF_BYTES)
            val n = input.read(buf)
            if (n <= 0) return@use false
            for (i in 0 until n) {
                if (buf[i] == 0.toByte()) return@use true
            }
            false
        }
    }.getOrDefault(false)

    /** Быстрый подсчёт числа строк текстового файла без декодирования мегабайт строк (бинарные -> 0). */
    fun countTextLines(file: File, maxBytes: Long = MAX_UNTRACKED_DIFF_BYTES): Int = runCatching {
        if (!file.isFile) return@runCatching 0
        val len = file.length()
        if (len <= 0L || len > maxBytes) return@runCatching 0
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            var checked = 0
            var lines = 0
            var lastByte: Byte = 0
            var hasAny = false
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                hasAny = true
                for (i in 0 until n) {
                    val b = buf[i]
                    if (checked < BINARY_SNIFF_BYTES) {
                        checked++
                        if (b == 0.toByte()) return@use 0
                    }
                    if (b == '\n'.code.toByte()) lines++
                    lastByte = b
                }
            }
            if (!hasAny) 0 else if (lastByte == '\n'.code.toByte()) lines else lines + 1
        }
    }.getOrDefault(0)

    /**
     * Потоковое чтение нового неотслеживаемого файла с лимитом байтов, строк и длины одной строки
     * (`MAX_SINGLE_LINE_CHARS`) + быстрой проверкой на бинарный файл по первым 8 KiB (DSH-029, AG-OPT-11).
     */
    fun readUntrackedFileDiff(
        file: File,
        maxLines: Int = MAX_LINES,
        maxBytes: Long = MAX_UNTRACKED_DIFF_BYTES,
        maxLineChars: Int = MAX_SINGLE_LINE_CHARS,
    ): List<WorkspaceGit.DiffLine> {
        if (!file.isFile) return emptyList()
        val length = file.length()
        if (length == 0L) return listOf(WorkspaceGit.DiffLine.Hunk("@@ -0,0 +0,0 @@"))
        if (isBinaryFile(file)) return listOf(WorkspaceGit.DiffLine.Hunk("Binary file"))
        val logical = ArrayList<String>()
        var bytesRead = 0L
        var lastChar = '\u0000'
        var hasContent = false
        var truncated = false
        var lineClipped = false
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
                            if (lineClipped) sb.append('…')
                            logical += sb.toString()
                            sb.setLength(0)
                            lineClipped = false
                            if (logical.size >= maxLines) {
                                truncated = true
                                break
                            }
                        } else if (sb.length < maxLineChars) {
                            sb.append(ch)
                        } else {
                            lineClipped = true
                        }
                    }
                    if (truncated) break
                }
            }
        }.isSuccess
        if (!readOk || !hasContent) return emptyList()
        if ((sb.isNotEmpty() || lineClipped) && logical.size < maxLines) {
            if (lineClipped) sb.append('…')
            logical += sb.toString()
        }
        val rows = ArrayList<WorkspaceGit.DiffLine>(logical.size + 2)
        rows += WorkspaceGit.DiffLine.Hunk("@@ -0,0 +1,${logical.size} @@")
        logical.forEachIndexed { idx, line -> rows += WorkspaceGit.DiffLine.Line('+', idx + 1, line) }
        if (!truncated && lastChar != '\n') rows += WorkspaceGit.DiffLine.NoNewline('+')
        return rows
    }

    /**
     * Полный разбор `git status --porcelain=v2 --branch -z -uall` в единую структуру
     * с сохранением ветки, флага `hasHead`, `R`/`C` `oldPath`, `staged` и `intent-to-add` (`OPT-11`).
     */
    fun parsePorcelainV2Status(raw: String): PorcelainV2Status {
        val parts = raw.split('\u0000')
        var branchOid = ""
        var branchHead = ""
        val entries = ArrayList<WorkspaceGit.PorcelainEntry>()
        val stagedPaths = LinkedHashSet<String>()
        val conflictedPaths = LinkedHashSet<String>()
        var hasTrackedChanges = false
        var i = 0
        while (i < parts.size) {
            val rec = parts[i]
            if (rec.isEmpty()) {
                i++
                continue
            }
            when (rec[0]) {
                '#' -> {
                    when {
                        rec.startsWith("# branch.oid ") -> branchOid = rec.removePrefix("# branch.oid ").trim()
                        rec.startsWith("# branch.head ") -> branchHead = rec.removePrefix("# branch.head ").trim()
                    }
                    i++
                }
                '1' -> {
                    // 1 <XY> <sub> <mH> <mI> <mW> <hH> <hI> <path>
                    val cols = rec.split(' ', limit = 9)
                    if (cols.size == 9 && cols[1].length >= 2) {
                        val x = if (cols[1][0] == '.') ' ' else cols[1][0]
                        val y = if (cols[1][1] == '.') ' ' else cols[1][1]
                        val path = cols[8]
                        val kind = kindOf(x, y)
                        entries += WorkspaceGit.PorcelainEntry(path = path, oldPath = null, x = x, y = y, kind = kind)
                        if (x != ' ' && x != '?' && x != '!') stagedPaths += path
                        hasTrackedChanges = true
                    }
                    i++
                }
                '2' -> {
                    // 2 <XY> <sub> <mH> <mI> <mW> <hH> <hI> <X><score> <path>\0<origPath>
                    val cols = rec.split(' ', limit = 10)
                    val origPath = if (i + 1 < parts.size) parts[i + 1] else null
                    if (cols.size == 10 && cols[1].length >= 2) {
                        val x = if (cols[1][0] == '.') ' ' else cols[1][0]
                        val y = if (cols[1][1] == '.') ' ' else cols[1][1]
                        val path = cols[9]
                        val kind = kindOf(x, y)
                        entries += WorkspaceGit.PorcelainEntry(path = path, oldPath = origPath, x = x, y = y, kind = kind)
                        if (x != ' ' && x != '?' && x != '!') stagedPaths += path
                        hasTrackedChanges = true
                    }
                    i += 2
                }
                'u' -> {
                    // u <XY> <sub> <m1> <m2> <m3> <mW> <h1> <h2> <h3> <path>
                    val cols = rec.split(' ', limit = 11)
                    if (cols.size == 11 && cols[1].length >= 2) {
                        val x = if (cols[1][0] == '.') ' ' else cols[1][0]
                        val y = if (cols[1][1] == '.') ' ' else cols[1][1]
                        val path = cols[10]
                        entries += WorkspaceGit.PorcelainEntry(path = path, oldPath = null, x = x, y = y, kind = kindOf(x, y))
                        conflictedPaths += path
                        hasTrackedChanges = true
                    }
                    i++
                }
                '?' -> {
                    if (rec.length > 2 && rec[1] == ' ') {
                        val path = rec.substring(2)
                        entries += WorkspaceGit.PorcelainEntry(
                            path = path,
                            oldPath = null,
                            x = '?',
                            y = '?',
                            kind = WorkspaceGit.Kind.ADDED,
                        )
                    }
                    i++
                }
                else -> i++
            }
        }
        val hasHead = branchOid.isNotEmpty() && branchOid != "(initial)"
        val branch = when {
            branchHead.isNotEmpty() && branchHead != "(detached)" -> branchHead
            hasHead -> branchOid.take(7)
            else -> ""
        }
        return PorcelainV2Status(
            branch = branch,
            hasHead = hasHead,
            entries = entries,
            stagedPaths = stagedPaths,
            hasTrackedChanges = hasTrackedChanges,
            conflictedPaths = conflictedPaths,
        )
    }

    private fun kindOf(x: Char, y: Char): WorkspaceGit.Kind = when {
        x == 'R' -> WorkspaceGit.Kind.RENAMED
        x == '?' || x == 'A' || y == 'A' || x == 'C' -> WorkspaceGit.Kind.ADDED
        x == 'D' || y == 'D' -> WorkspaceGit.Kind.DELETED
        else -> WorkspaceGit.Kind.MODIFIED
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

    /** Разбор списка удалённых веток (`git branch -r --format=%(refname:short)`), без `HEAD` и ссылок на `HEAD`. */
    fun parseRemoteBranches(raw: String): List<String> = raw.lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && it != "HEAD" && !it.endsWith("/HEAD") }
        .distinct()
        .sorted()
}
