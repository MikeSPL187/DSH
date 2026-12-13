package com.dsh.runtime.host

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.eclipse.jgit.dircache.DirCache
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.internal.storage.file.FileRepository
import org.eclipse.jgit.lib.CommitBuilder
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.treewalk.FileTreeIterator
import org.eclipse.jgit.treewalk.TreeWalk
import org.eclipse.jgit.treewalk.WorkingTreeIterator
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.UUID
import kotlin.concurrent.withLock

/**
 * Точки возврата файлов проекта: перед каждым сообщением агенту приложение снимает папку проекта в отдельное
 * хранилище git в своих личных файлах. В сам проект ничего не пишется — ни `.git`, ни ссылок; его собственный git не меняется.
 *
 * Снимаются файлы до [MAX_FILE_BYTES], не больше [MAX_FILES]; `.gitignore` проекта соблюдается, тяжёлые
 * пересобираемые и служебные папки ([SKIP_DIRS], включая `attachments`) пропускаются — их возврат не трогает.
 */
class FileCheckpoints(private val project: File, storeRoot: File) {

    /** Точка: id коммита, сессия, время, хэши текста и стабильные ключи (`key`, `requestId`, `messageId`, `seq`). */
    @Serializable
    data class Point(
        val id: String,
        val session: String,
        val at: Long,
        val textHash: Int,
        val files: Int,
        val key: String = "",
        val textSha256: String = "",
        val requestId: String = "",
        val messageId: String = "",
        val seq: Long = 0L,
    ) {
        fun refKey(): String = key.ifBlank { id }
    }

    /** Что сделает возврат к точке: изменит файлы, вернёт удалённые после неё, удалит появившиеся после неё. */
    data class Preview(val modified: List<String>, val restored: List<String>, val removed: List<String>) {
        val total: Int get() = modified.size + restored.size + removed.size
    }

    /** Исключение при изменении фактического diff относительно подтверждённого пользователем предпросмотра (DSH-182). */
    class PreviewChangedException(val actual: Preview) : IllegalStateException("Project files changed since rewind preview")

    private val dir = storageDirFor(project, storeRoot)
    private val gitDir = File(dir, "store.git")
    private val indexFile = File(dir, "points.json")
    private val groupsFile = File(dir, "variants.json")
    private val metaFile = File(dir, "meta.json")
    private val statFile = File(dir, "stat-cache.json")
    private val storeLock = FileCheckpointsStore.lockFor(dir)
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var activeWarmCancel: java.util.concurrent.atomic.AtomicBoolean? = null
    private val warmInProgress = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun repo(): FileRepository {
        GitHubPush.isolate()
        val fresh = !gitDir.isDirectory
        val r = FileRepository(org.eclipse.jgit.storage.file.FileRepositoryBuilder().setGitDir(gitDir).setWorkTree(project).setup())
        if (fresh) {
            r.create(false)
            r.config.apply {
                setBoolean("core", null, "logallrefupdates", false); setInt("gc", null, "auto", 0)
                setInt("core", null, "compression", 1); setInt("core", null, "loosecompression", 1); save()
            }
        }
        return r
    }

    fun points(): List<Point> = storeLock.withLock {
        runCatching { FileCheckpointsStore.readListStrict<Point>(indexFile, json) }.getOrDefault(emptyList())
    }

    /**
     * Снять точку перед сообщением [text] сессии [session]. null — не снята (папки нет, отменено,
     * повреждён индекс или ошибка): отправка от этого не зависит.
     */
    fun snapshot(
        session: String,
        text: String,
        now: Long = System.currentTimeMillis(),
        requestId: String = "",
        messageId: String = "",
        seq: Long = 0L,
        cancelCheck: () -> Boolean = { false },
    ): Point? {
        // Прерываем фоновый прогрев warm(), чтобы не ждать его на storeLock перед отправкой промпта (OPT-30).
        activeWarmCancel?.set(true)
        return storeLock.withLock {
        runCatching {
            if (!project.isDirectory || cancelCheck()) return null
            // Строгое чтение индекса ДО записи: повреждённый points.json не перезаписывается одной записью (DSH-099).
            val existingPoints = FileCheckpointsStore.readListStrict<Point>(indexFile, json)
            val pointKey = UUID.randomUUID().toString()
            repo().use { r ->
                val (tree, files) = writeTree(r, cancelCheck) ?: return null
                if (cancelCheck()) return null
                val commit = r.newObjectInserter().use { ins ->
                    val who = PersonIdent("DSH", "dsh@localhost", java.util.Date(now), java.util.TimeZone.getTimeZone("UTC"))
                    ins.insert(
                        CommitBuilder().apply {
                            setTreeId(tree)
                            author = who
                            committer = who
                            // Уникальный ключ в сообщении коммита исключает коллизию id в одной секунде (DSH-018).
                            message = "checkpoint $session #$pointKey"
                        }
                    ).also { ins.flush() }
                }
                if (cancelCheck()) return null
                // Ссылка именуется по уникальному ключу записи (DSH-018).
                r.updateRef("refs/dsh/cp/$pointKey").apply { setNewObjectId(commit) }.forceUpdate()
                val trimmed = text.trim()
                val point = Point(
                    id = commit.name,
                    session = session,
                    at = now,
                    textHash = trimmed.hashCode(),
                    files = files,
                    key = pointKey,
                    textSha256 = FileCheckpointsStore.sha256(trimmed),
                    requestId = requestId,
                    messageId = messageId,
                    seq = seq,
                )
                save(prune(r, existingPoints + point))
                point
            }
        }.getOrNull()
        }
    }

    /**
     * Точка, снятая перед сообщением [text] сессии [session], отправленным около [sentAt]; null — такой нет.
     * Сначала ищется точная привязка по `messageId` / `requestId` / `seq`, затем по полному SHA-256 текста (DSH-098).
     */
    fun pointFor(
        session: String,
        text: String,
        sentAt: Long,
        messageId: String = "",
        requestId: String = "",
        seq: Long = 0L,
    ): Point? {
        val all = points().filter { it.session == session }
        if (messageId.isNotBlank()) {
            all.lastOrNull { it.messageId == messageId || it.requestId == messageId }?.let { return it }
        }
        if (requestId.isNotBlank()) {
            all.lastOrNull { it.requestId == requestId }?.let { return it }
        }
        if (seq > 0L) {
            all.lastOrNull { it.seq == seq }?.let { return it }
        }
        val trimmed = text.trim()
        val hash = trimmed.hashCode()
        val sha = FileCheckpointsStore.sha256(trimmed)
        return all.filter { p ->
            val idConflict = (requestId.isNotBlank() && p.requestId.isNotBlank() && p.requestId != requestId) ||
                (messageId.isNotBlank() && p.messageId.isNotBlank() && p.messageId != messageId) ||
                (seq > 0L && p.seq > 0L && p.seq != seq)
            if (idConflict) return@filter false
            val textMatches = if (p.textSha256.isNotEmpty()) p.textSha256 == sha else p.textHash == hash
            textMatches && kotlin.math.abs(p.at - sentAt) < MATCH_WINDOW_MS
        }.minByOrNull { kotlin.math.abs(it.at - sentAt) }
    }

    fun pointById(id: String): Point? = points().firstOrNull { it.id == id }

    /** Чем снимок [to] отличается от снимка [from]. */
    fun changes(from: Point, to: Point): Preview? = storeLock.withLock {
        runCatching {
            repo().use { r -> diff(r, readCommit(r, ObjectId.fromString(from.id)).tree, readCommit(r, ObjectId.fromString(to.id)).tree) }
        }.getOrNull()
    }

    @Serializable
    data class Variant(
        val session: String,
        val result: String? = null,
        val promptMessageId: String = "",
        val promptSeq: Long = 0L,
    )

    @Serializable
    data class Group(
        val origin: String,
        val textHash: Int,
        val variants: List<Variant>,
        val originMessageId: String = "",
        val originSeq: Long = 0L,
        val textSha256: String = "",
    )

    fun groups(): List<Group> = storeLock.withLock {
        runCatching { FileCheckpointsStore.readListStrict<Group>(groupsFile, json) }.getOrDefault(emptyList())
    }

    /** Все группы, в которых участвует сессия [session] (DSH-177). */
    fun groupsOf(session: String): List<Group> = groups().filter { g -> g.variants.any { it.session == session } }

    /** Группа, в которой есть сессия [session]; null — сессия не вариант. */
    fun groupOf(session: String): Group? = groups().lastOrNull { g -> g.variants.any { it.session == session } }

    /** Заменить группу с тем же [Group.origin] (или добавить); защищена от перезаписи битого `variants.json` (DSH-180). */
    fun putGroup(group: Group) = storeLock.withLock {
        val existing = FileCheckpointsStore.readListStrict<Group>(groupsFile, json)
        val all = existing.filter { it.origin != group.origin } + group
        FileCheckpointsStore.writeAtomically(groupsFile, json.encodeToString(all.takeLast(KEEP_GROUPS)))
    }

    /** Удалить группу по [origin] при откате незавершённого создания варианта (DSH-179). */
    fun removeGroup(origin: String) = storeLock.withLock {
        val existing = FileCheckpointsStore.readListStrict<Group>(groupsFile, json)
        val all = existing.filter { it.origin != origin }
        FileCheckpointsStore.writeAtomically(groupsFile, json.encodeToString(all.takeLast(KEEP_GROUPS)))
    }

    /** Обновить кэш снимков без точки: следующий снимок перед сообщением будет быстрым (коалесируется и прерывается при [snapshot]). */
    fun warm() {
        if (!warmInProgress.compareAndSet(false, true)) return
        val cancel = java.util.concurrent.atomic.AtomicBoolean(false)
        activeWarmCancel = cancel
        try {
            storeLock.withLock {
                if (cancel.get()) return@withLock
                runCatching { if (project.isDirectory) repo().use { writeTree(it, cancelCheck = { cancel.get() }) } }
            }
        } finally {
            if (activeWarmCancel === cancel) activeWarmCancel = null
            warmInProgress.set(false)
        }
    }

    /** Что изменится, если вернуть файлы к [point]. */
    fun preview(point: Point): Preview? = storeLock.withLock {
        runCatching {
            repo().use { r ->
                val (current, _) = writeTree(r) ?: return null
                val target = readCommit(r, ObjectId.fromString(point.id)).tree
                filterProtectedChanges(diff(r, current, target), r, target)
            }
        }.getOrNull()
    }

    /**
     * Вернуть файлы к [point] транзакционно.
     * - Защищает файлы, пропущенные при индексации (`> MAX_FILE_BYTES` и `.gitignore`) от перезаписи/удаления (DSH-014).
     * - Проверяет конфликты типов и `expectedPreview` ДО создания `UNDO_TEXT` и записи, откатывает частичные правки при сбое (DSH-015, DSH-182).
     */
    fun restore(
        point: Point,
        session: String,
        expectedPreview: Preview? = null,
    ): Result<Pair<Preview, Point>> = storeLock.withLock {
        runCatching {
            if (!project.isDirectory) error("project directory missing")
            val existingPoints = FileCheckpointsStore.readListStrict<Point>(indexFile, json)
            repo().use { r ->
                val (currentTree, currentFiles) = writeTree(r) ?: error("cannot snapshot current files")
                val target = readCommit(r, ObjectId.fromString(point.id)).tree
                val rawChange = diff(r, currentTree, target)
                val change = filterProtectedChanges(rawChange, r, target)
                if (expectedPreview != null && !samePreview(change, expectedPreview)) {
                    throw PreviewChangedException(change)
                }
                val want = (change.modified + change.restored).toSet()
                val wantTargets = want.associateWith { safeFile(it) }
                val removeTargets = change.removed.associateWith { safeFile(it) }
                val removePaths = removeTargets.values.map { it.toPath().normalize() }.toSet()

                FileCheckpointsStore.validateNoTypeConflicts(project, wantTargets, removePaths)

                // Только после всех проверок фиксируем undo-точку и выполняем транзакционную запись (DSH-015).
                val before = commitTreePoint(
                    r = r,
                    existingPoints = existingPoints,
                    tree = currentTree,
                    files = currentFiles,
                    session = session,
                    text = UNDO_TEXT,
                )
                FileCheckpointsStore.applyRestoreTransactionally(
                    project = project,
                    storeDir = dir,
                    repo = r,
                    targetTree = target,
                    wantTargets = wantTargets,
                    removeTargets = removeTargets,
                )
                change to before
            }
        }
    }

    private fun commitTreePoint(
        r: FileRepository,
        existingPoints: List<Point>,
        tree: ObjectId,
        files: Int,
        session: String,
        text: String,
        now: Long = System.currentTimeMillis(),
        requestId: String = "",
        messageId: String = "",
        seq: Long = 0L,
    ): Point {
        val pointKey = UUID.randomUUID().toString()
        val commit = r.newObjectInserter().use { ins ->
            val who = PersonIdent("DSH", "dsh@localhost", java.util.Date(now), java.util.TimeZone.getTimeZone("UTC"))
            ins.insert(
                CommitBuilder().apply {
                    setTreeId(tree)
                    author = who
                    committer = who
                    message = "checkpoint $session #$pointKey"
                }
            ).also { ins.flush() }
        }
        r.updateRef("refs/dsh/cp/$pointKey").apply { setNewObjectId(commit) }.forceUpdate()
        val trimmed = text.trim()
        val point = Point(
            id = commit.name,
            session = session,
            at = now,
            textHash = trimmed.hashCode(),
            files = files,
            key = pointKey,
            textSha256 = FileCheckpointsStore.sha256(trimmed),
            requestId = requestId,
            messageId = messageId,
            seq = seq,
        )
        save(prune(r, existingPoints + point))
        return point
    }

    /**
     * Исключить из перезаписи и автоудаления файлы, пропущенные в текущем или целевом снимке (`> MAX_FILE_BYTES` или `.gitignore`),
     * чтобы `restore -> undo` не уничтожил неотслеживаемые файлы без undo-копии (DSH-014).
     */
    private fun filterProtectedChanges(change: Preview, repo: FileRepository, targetTree: ObjectId): Preview {
        val targetIgnoreRules = loadTargetIgnoreRules(repo, targetTree)
        // Если файл числится в restored (его нет в снимке `before`), но на диске он уже есть — значит `writeTree` его пропустил.
        val safeRestored = change.restored.filter { rel ->
            val f = runCatching { safeFile(rel) }.getOrNull() ?: return@filter false
            val p = f.toPath()
            !(Files.exists(p, LinkOption.NOFOLLOW_LINKS) && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
        }
        // Не удалять файлы > MAX_FILE_BYTES и файлы, игнорируемые правилами `.gitignore` в целевом дереве (DSH-014).
        val safeRemoved = change.removed.filter { rel ->
            if (isIgnoredByTargetRules(rel, targetIgnoreRules)) return@filter false
            val f = runCatching { safeFile(rel) }.getOrNull() ?: return@filter false
            val p = f.toPath()
            !Files.exists(p, LinkOption.NOFOLLOW_LINKS) ||
                (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) && f.length() <= MAX_FILE_BYTES)
        }
        return Preview(modified = change.modified, restored = safeRestored, removed = safeRemoved)
    }

    private fun loadTargetIgnoreRules(repo: FileRepository, targetTree: ObjectId): Map<String, org.eclipse.jgit.ignore.IgnoreNode> {
        val rules = HashMap<String, org.eclipse.jgit.ignore.IgnoreNode>()
        runCatching {
            TreeWalk(repo).use { tw ->
                tw.addTree(targetTree)
                tw.isRecursive = true
                while (tw.next()) {
                    if (tw.nameString != ".gitignore") continue
                    val mode = tw.getFileMode(0)
                    if (mode != FileMode.REGULAR_FILE && mode != FileMode.EXECUTABLE_FILE) continue
                    val dirKey = tw.pathString.substringBeforeLast('/', "")
                    val node = org.eclipse.jgit.ignore.IgnoreNode()
                    repo.open(tw.getObjectId(0)).openStream().use { node.parse(it) }
                    rules[dirKey] = node
                }
            }
        }
        return rules
    }

    private fun isIgnoredByTargetRules(rel: String, rules: Map<String, org.eclipse.jgit.ignore.IgnoreNode>): Boolean {
        if (rules.isEmpty()) return false
        val segments = rel.split('/')
        // Спецификация gitignore(5): сначала проверяем родительские каталоги сверху вниз с isDirectory = true (DSH-014).
        for (prefixLen in 1 until segments.size) {
            if (matchTargetIgnoreRules(segments, prefixLen, isDirectory = true, rules) ==
                org.eclipse.jgit.ignore.IgnoreNode.MatchResult.IGNORED
            ) {
                return true
            }
        }
        return matchTargetIgnoreRules(segments, segments.size, isDirectory = false, rules) ==
            org.eclipse.jgit.ignore.IgnoreNode.MatchResult.IGNORED
    }

    private fun matchTargetIgnoreRules(
        segments: List<String>,
        length: Int,
        isDirectory: Boolean,
        rules: Map<String, org.eclipse.jgit.ignore.IgnoreNode>,
    ): org.eclipse.jgit.ignore.IgnoreNode.MatchResult {
        // Проверяем от самой вложенной родительской папки до корня проекта (приоритет gitignore).
        for (depth in (length - 1) downTo 0) {
            val dirKey = if (depth == 0) "" else segments.subList(0, depth).joinToString("/")
            val node = rules[dirKey] ?: continue
            val subPath = segments.subList(depth, length).joinToString("/")
            val result = node.isIgnored(subPath, isDirectory)
            if (result == org.eclipse.jgit.ignore.IgnoreNode.MatchResult.IGNORED ||
                result == org.eclipse.jgit.ignore.IgnoreNode.MatchResult.NOT_IGNORED
            ) {
                return result
            }
        }
        return org.eclipse.jgit.ignore.IgnoreNode.MatchResult.CHECK_PARENT
    }

    private fun samePreview(a: Preview, b: Preview): Boolean =
        a.modified.toSet() == b.modified.toSet() &&
            a.restored.toSet() == b.restored.toSet() &&
            a.removed.toSet() == b.removed.toSet()

    private fun safeFile(path: String): File {
        require(path.isNotBlank() && !path.startsWith("/") && '\u0000' !in path && '\\' !in path) { "invalid checkpoint path: $path" }
        val segments = path.split('/')
        require(segments.all { it.isNotEmpty() && it != "." && it != ".." }) { "path traversal in checkpoint: $path" }
        val projectRoot = project.canonicalFile.toPath()
        var cur = projectRoot
        for (i in segments.indices) {
            cur = cur.resolve(segments[i])
            if (i < segments.lastIndex && Files.isSymbolicLink(cur)) {
                throw IllegalArgumentException("symlink parent in checkpoint path: $path")
            }
        }
        val normalized = cur.normalize()
        require(normalized.startsWith(projectRoot) && normalized != projectRoot) { "path outside project" }
        return normalized.toFile()
    }

    private fun diff(r: FileRepository, from: ObjectId, to: ObjectId): Preview {
        val modified = ArrayList<String>(); val restored = ArrayList<String>(); val removed = ArrayList<String>()
        TreeWalk(r).use { tw ->
            tw.addTree(from); tw.addTree(to); tw.isRecursive = true
            tw.filter = org.eclipse.jgit.treewalk.filter.TreeFilter.ANY_DIFF
            while (tw.next()) {
                val inFrom = !tw.getObjectId(0).equals(ObjectId.zeroId())
                val inTo = !tw.getObjectId(1).equals(ObjectId.zeroId())
                when {
                    inFrom && inTo -> modified += tw.pathString
                    inTo -> restored += tw.pathString
                    else -> removed += tw.pathString
                }
            }
        }
        return Preview(modified, restored, removed)
    }

    /** Прочитать коммит без затенения метода `Repository.parseCommit` (DSH-097). */
    private fun readCommit(repo: FileRepository, id: ObjectId): RevCommit = RevWalk(repo).use { it.parseCommit(id) }

    private fun writeTree(r: FileRepository, cancelCheck: () -> Boolean = { false }): Pair<ObjectId, Int>? {
        val indexMtimeMs = r.indexFile.takeIf { it.isFile }?.lastModified() ?: 0L
        val indexCtimeNanos = r.indexFile.takeIf { it.isFile }?.let { FileCheckpointsStore.readFileTimes(it.toPath())?.second } ?: -1L
        val oldStats = FileCheckpointsStore.readStatCache(statFile, json)
        val newStats = HashMap<String, FileCheckpointsStore.StatEntry>(oldStats.size)
        val cache = DirCache.lock(r.indexFile, r.fs)
        try {
            val old = HashMap<String, DirCacheEntry>(cache.entryCount)
            for (i in 0 until cache.entryCount) cache.getEntry(i).let { old[it.pathString] = it }
            val builder = cache.builder()
            var files = 0
            var statsDirty = !statFile.isFile
            var indexDirty = !r.indexFile.isFile
            // Инкрементальные снимки используют loose-inserter (дешевле, чем создавать новый .pack/.idx на пару файлов, AG-OPT-12);
            // первичный снимок пустого хранилища использует pack-inserter для компактной пакетной записи.
            val inserter = if (old.isEmpty()) {
                r.objectDatabase.newPackInserter().apply { checkExisting(true) }
            } else {
                r.newObjectInserter()
            }
            inserter.use { ins ->
                TreeWalk(r).use { tw ->
                    val it = FileTreeIterator(r, FileTreeIterator.NoGitlinksStrategy.INSTANCE)
                    tw.addTree(it)
                    tw.isRecursive = false
                    while (tw.next()) {
                        if (cancelCheck()) return null
                        val wt = tw.getTree(0, WorkingTreeIterator::class.java)
                        val name = tw.nameString
                        if (wt.isEntryIgnored || (tw.isSubtree && name in SKIP_DIRS)) continue
                        if (tw.isSubtree) {
                            if (Files.isSymbolicLink(File(project, tw.pathString).toPath())) continue
                            tw.enterSubtree()
                            continue
                        }
                        val mode = wt.entryFileMode
                        // JGit FileTreeIterator уже классифицирует симлинки как FileMode.SYMLINK;
                        // фильтр REGULAR_FILE/EXECUTABLE_FILE отсекает их без дублирующего Files.isSymbolicLink (AG-OPT-12).
                        if (mode != FileMode.REGULAR_FILE && mode != FileMode.EXECUTABLE_FILE) continue
                        val len = wt.entryLength
                        if (len > MAX_FILE_BYTES) continue
                        if (++files > MAX_FILES) return null
                        val path = tw.pathString
                        val prev = old[path]
                        val modified = wt.entryLastModifiedInstant
                        val filePath = File(project, path).toPath()
                        val currentTimes = FileCheckpointsStore.readFileTimes(filePath)
                        val prevStat = oldStats[path]
                        val reuse = FileCheckpointsStore.canReuseBlob(prev, prevStat, len, modified, currentTimes, indexMtimeMs, indexCtimeNanos)
                        val id = if (reuse) prev!!.objectId
                        else wt.openEntryStream().use { s -> ins.insert(Constants.OBJ_BLOB, len, s) }
                        if (!reuse || prev == null || prev.fileMode != mode || prev.objectId != id) {
                            indexDirty = true
                        }
                        if (currentTimes != null) {
                            val entry = FileCheckpointsStore.StatEntry(len, currentTimes.first, currentTimes.second)
                            newStats[path] = entry
                            if (prevStat != entry) statsDirty = true
                        } else if (prevStat != null) {
                            statsDirty = true
                        }
                        builder.add(DirCacheEntry(path).apply {
                            fileMode = mode; setLength(len); setLastModified(modified); setObjectId(id)
                        })
                    }
                }
                if (cancelCheck()) return null
                if (files != old.size) indexDirty = true
                if (newStats.size != oldStats.size) statsDirty = true
                builder.finish()
                val tree = cache.writeTree(ins)
                ins.flush()
                if (indexDirty) {
                    cache.write()
                    cache.commit()
                }
                if (statsDirty) {
                    FileCheckpointsStore.writeStatCache(statFile, newStats, json)
                }
                return tree to files
            }
        } finally {
            cache.unlock()
        }
    }

    /** Оставить последние [KEEP] точек и точки вариантов; при битом `variants.json` очистка и GC пропускаются (DSH-017, DSH-018, DSH-180). */
    private fun prune(r: FileRepository, all: List<Point>): List<Point> {
        val groups = try {
            FileCheckpointsStore.readListStrict<Group>(groupsFile, json)
        } catch (_: FileCheckpointsStore.CorruptIndexException) {
            return all
        } catch (_: Exception) {
            if (groupsFile.exists()) return all
            emptyList()
        }
        val pinned = groups
            .flatMap { g -> listOf(g.origin) + g.variants.mapNotNull { it.result } }
            .toSet()
        val recent = all.takeLast(KEEP).toSet()
        val keep = all.filter { it in recent || it.id in pinned }
        val keptRefKeys = keep.map { it.refKey() }.toSet()
        val keptIds = keep.map { it.id }.toSet()
        (all - keep.toSet()).forEach { p ->
            val rk = p.refKey()
            // Не удаляем ссылку, если она всё ещё используется оставшимися точками (DSH-018).
            if (rk !in keptRefKeys && (p.key.isNotEmpty() || p.id !in keptIds)) {
                r.updateRef("refs/dsh/cp/$rk").apply { isForceUpdate = true }.delete()
            }
        }
        val counter = FileCheckpointsStore.incrementSnapshotCounter(metaFile, json)
        if (counter % GC_EVERY == 0L) runCatching {
            org.eclipse.jgit.api.Git(r).gc().setExpire(java.util.Date(System.currentTimeMillis() - 3_600_000L)).call()
        }
        return keep
    }

    private fun save(points: List<Point>) {
        FileCheckpointsStore.writeAtomically(indexFile, json.encodeToString(points))
    }

    companion object {
        const val MAX_FILE_BYTES = 5L * 1024 * 1024
        const val MAX_FILES = 20_000
        const val KEEP = 200
        private const val GC_EVERY = 50
        private const val MATCH_WINDOW_MS = 10 * 60_000L
        /** Текст «сообщения» служебной точки «как было перед возвратом». */
        const val UNDO_TEXT = "\u0000dsh-undo"
        /** Текст служебной точки «результат варианта». */
        const val VARIANT_TEXT = "\u0000dsh-variant"
        private const val KEEP_GROUPS = 50
        /** Пересобираемые и служебные папки (включая `attachments` для защиты ожидающих вложений, DSH-183). */
        val SKIP_DIRS = setOf(
            ".git", "node_modules", "build", ".gradle", "dist", "target",
            ".venv", "venv", "__pycache__", ".next", ".cache", ".dsh-attachments", "attachments",
        )

        fun storageDirFor(project: File, storeRoot: File): File {
            val canonical = runCatching { project.canonicalPath }.getOrDefault(project.absolutePath)
            return File(storeRoot, sha1(canonical).take(16))
        }

        /** Перенести хранилище контрольных точек при переименовании папки проекта (DSH-020). */
        fun moveStorage(oldProject: File, newProject: File, storeRoot: File): Boolean {
            val oldDir = storageDirFor(oldProject, storeRoot)
            val newDir = storageDirFor(newProject, storeRoot)
            if (oldDir.absolutePath == newDir.absolutePath) return true
            val firstLock = FileCheckpointsStore.lockFor(if (oldDir.absolutePath <= newDir.absolutePath) oldDir else newDir)
            val secondLock = FileCheckpointsStore.lockFor(if (oldDir.absolutePath <= newDir.absolutePath) newDir else oldDir)
            return firstLock.withLock {
                secondLock.withLock {
                    if (!oldDir.isDirectory) return@withLock true
                    if (newDir.exists()) SafeFiles.deleteTree(newDir)
                    newDir.parentFile?.mkdirs()
                    val moved = oldDir.renameTo(newDir) || runCatching {
                        SafeFiles.copyTree(oldDir, newDir, overwrite = true)
                        SafeFiles.deleteTree(oldDir)
                        true
                    }.getOrDefault(false)
                    if (moved) {
                        FileCheckpointsStore.evictStatCache(oldDir)
                        FileCheckpointsStore.evictStatCache(newDir)
                    }
                    moved
                }
            }
        }

        private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
