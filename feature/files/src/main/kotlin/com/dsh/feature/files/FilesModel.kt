package com.dsh.feature.files

import com.dsh.core.model.SafeChildStat
import com.dsh.core.model.WorkspacePathGuard
import java.io.File

/** Вид изменения файла в git. */
enum class ChangeKind { MODIFIED, ADDED, DELETED, RENAMED }

/** Незакоммиченное изменение: путь от корня проекта, строки, флаг индексации (`staged`) и `oldPath` для переименований (DSH-027). */
data class GitChange(
    val path: String,
    val kind: ChangeKind,
    val added: Int,
    val deleted: Int,
    val staged: Boolean = false,
    val oldPath: String? = null,
    val conflicted: Boolean = false,
)

/** Ветка и незакоммиченные изменения проекта. */
data class GitInfo(val branch: String, val changes: List<GitChange>)

/** Типизированное состояние Git для UI (без маскировки ошибок под «Нет изменений», DSH-164). */
sealed interface GitStatusResult {
    data class Clean(val info: GitInfo) : GitStatusResult
    data class Dirty(val info: GitInfo) : GitStatusResult
    data object NotARepo : GitStatusResult
    data object Unavailable : GitStatusResult
    data object UnsafeConfig : GitStatusResult
}

/** Список локальных и удалённых веток репозитория. */
data class BranchesInfo(val current: String, val branches: List<String>, val remoteBranches: List<String> = emptyList())

/** Один Git Worktree в UI (`dirtyCount`: -1 — не проверялся, 0 — чистый, >0 — число изменённых файлов). */
data class WorktreeRow(val path: String, val branch: String, val head: String, val main: Boolean = false, val dirtyCount: Int = -1)

/** Строка диффа: заголовок блока, строка с номером и знаком (`' '`, `'+'`, `'-'`) или маркер `\ No newline`. */
sealed interface DiffRow {
    data class Hunk(val text: String) : DiffRow
    data class Line(val sign: Char, val number: Int, val text: String) : DiffRow
    /** Маркер `\ No newline at end of file` на стороне [side] (`'+'`, `'-'` или `' '`). */
    data class NoNewline(val side: Char) : DiffRow
}

/**
 * Git проекта для экрана «Файлы». Реализация — в приложении (git внутри Linux).
 * Все пути — от корня проекта, через `/`.
 */
interface FilesGit {
    /** null — git ещё недоступен (Linux не установлен) или папка не репозиторий. */
    suspend fun status(): GitInfo?

    /** Типизированный статус репозитория (`Clean`/`Dirty`/`NotARepo`/`Unavailable`/`UnsafeConfig`); null — использовать [status] (DSH-164). */
    suspend fun statusResult(): GitStatusResult? = null

    suspend fun diff(path: String): List<DiffRow>

    /** Дифф `index -> worktree` (непроиндексированные изменения) для корректного `stageHunk` (DSH-031). */
    suspend fun diffUnstaged(path: String): List<DiffRow> = diff(path)

    /** Дифф `HEAD -> index` (проиндексированные изменения) для корректного `unstageHunk` (DSH-031). */
    suspend fun diffStaged(path: String): List<DiffRow> = emptyList()
    suspend fun revert(change: GitChange): Boolean
    suspend fun clone(url: String, intoDir: String): Result<Unit>

    /** Автор коммитов (имя, почта); null — не задан, лист коммита спросит. */
    suspend fun identity(): Pair<String, String>? = null
    suspend fun setIdentity(name: String, email: String): Boolean = false

    /** Закоммитить все изменения; успех — короткий хэш, ошибка — последняя строка git. */
    suspend fun commit(message: String): Result<String> = Result.failure(UnsupportedOperationException())

    /** Неотправленные коммиты (число, тема последнего); null — не узнать. */
    suspend fun unpushed(): Pair<Int, String>? = null

    /** Куда уйдёт отправка («origin/main»); null — отправить некуда (не GitHub по https, нет ветки). */
    suspend fun pushTarget(): String? = null

    /** Отправить текущую ветку; успех — куда ушло, ошибка — [PushException]. */
    suspend fun push(): Result<String> = Result.failure(PushException(PushProblem.OTHER))

    /** Ветка, база и запрос на слияние из неё; null — проект не на GitHub или ветку не узнать. */
    suspend fun branchState(): BranchState? = null

    /** Перенести неотправленные коммиты в новую ветку [name] и перейти на неё; файлы не меняются. */
    suspend fun moveToBranch(name: String): Result<Unit> = Result.failure(UnsupportedOperationException())

    /** Сообщения коммитов ветки, которых нет в базе (новые первыми), — для названия и описания запроса. */
    suspend fun branchCommits(): List<String> = emptyList()

    /** Открыть запрос на слияние из текущей ветки в базу с проверкой зафиксированных в форме веток (DSH-162). */
    suspend fun createPull(
        title: String,
        body: String,
        draft: Boolean,
        expectedHead: String? = null,
        expectedBase: String? = null,
    ): Result<PullInfo> = Result.failure(PullException(PullProblem.OTHER))

    /** История текущей ветки, новые первыми: [limit] коммитов после [skip]; null — git недоступен. */
    suspend fun log(skip: Int, limit: Int): List<CommitInfo>? = null

    /** Файлы коммита против первого родителя; null — не прочитать. */
    suspend fun commitFiles(hash: String): List<CommitFile>? = null

    /** Разница файла [file] в коммите [hash]. */
    suspend fun commitDiff(hash: String, file: CommitFile): List<DiffRow> = emptyList()

    /** Добавить файл в индекс (selective staging). */
    suspend fun stage(path: String): Boolean = false

    /** Убрать файл из индекса; для переименований передаётся также [oldPath] (DSH-027). */
    suspend fun unstage(path: String, oldPath: String? = null): Boolean = false

    /** Добавить один ханк (`index -> worktree`) в индекс (DSH-031). */
    suspend fun stageHunk(path: String, hunk: List<DiffRow>): Boolean = false

    /** Убрать один ханк (`HEAD -> index`) из индекса (DSH-031). */
    suspend fun unstageHunk(path: String, hunk: List<DiffRow>): Boolean = false

    /** Закоммитить только проиндексированные изменения (`stagedOnly = true`). */
    suspend fun commitStaged(message: String): Result<String> = commit(message)

    /** Изолированный fast-forward pull; успех — описание результата (`updated` / `up-to-date`). */
    suspend fun pull(): Result<Boolean> = Result.failure(UnsupportedOperationException())

    /** Локальные ветки и текущая ветка. */
    suspend fun branches(): BranchesInfo? = null

    /** Переключиться на ветку [branch]. */
    suspend fun checkout(branch: String): Result<Unit> = Result.failure(UnsupportedOperationException())

    /** Создать и переключиться на новую ветку [branch]. */
    suspend fun createBranch(branch: String): Result<Unit> = Result.failure(UnsupportedOperationException())

    /** Список Git Worktrees проекта. */
    suspend fun listWorktrees(): List<WorktreeRow> = emptyList()

    /** Создать новый Worktree с веткой [name]. */
    suspend fun createWorktree(name: String): Result<WorktreeRow> = Result.failure(UnsupportedOperationException())

    /** Создать новый Worktree с веткой [name] от исходной ветки [from]. */
    suspend fun createWorktreeFrom(name: String, from: String = "HEAD"): Result<WorktreeRow> = createWorktree(name)

    /** Пометить конфликт слияния решённым (`git add -- <path>`). */
    suspend fun resolveConflict(path: String): Boolean = stage(path)

    /** Удалить Worktree по [path]. */
    suspend fun removeWorktree(path: String, force: Boolean = false): Result<Unit> = Result.failure(UnsupportedOperationException())
}

/**
 * Коммит истории: хэши, автор, время (мс), тема и тело. [pushed] — есть ли на удалённом репозитории;
 * null — удалённых нет (метку «не отправлен» не показываем).
 */
data class CommitInfo(val hash: String, val short: String, val author: String, val time: Long, val subject: String, val body: String, val pushed: Boolean?)

/** Файл коммита: путь, прежний путь при переименовании, вид, строки (-1 — двоичный). */
data class CommitFile(val path: String, val oldPath: String?, val kind: ChangeKind, val added: Int, val deleted: Int)

/** Сколько коммитов показать на «Изменениях» до «Вся история». */
const val HISTORY_SHOW = 5
/** Страница «Всей истории». */
const val HISTORY_PAGE = 50

/** Тело коммита для телефона: строки абзаца, перенесённые по 72 знака, склеиваются; пустые строки и пункты списка остаются. */
internal fun unwrapBody(text: String): String =
    text.replace(Regex("""([^\n])\n(?![\n\-*•]|\d+\.)"""), "$1 ")

/** Запрос на слияние на GitHub. */
data class PullInfo(val number: Int, val url: String, val title: String, val draft: Boolean)

/**
 * Ветка для запроса на слияние.
 *
 * @param base ветка по умолчанию на GitHub — куда сливать.
 * @param onRemote ветка уже есть на GitHub (`origin/<ветка>`).
 * @param pull открытый запрос из этой ветки; null — нет (или не вошли в GitHub и не узнать).
 */
data class BranchState(val branch: String, val base: String, val onRemote: Boolean, val pull: PullInfo?)

/** Почему запрос на слияние не создан — у каждой причины своё объяснение. */
enum class PullProblem { NEED_LOGIN, AUTH, NO_ACCESS, EXISTS, NO_COMMITS, DRAFT_UNSUPPORTED, NOT_GITHUB, BRANCH_CHANGED, OTHER }

/** Ветка с таким именем уже есть. */
class BranchExistsException : Exception("branch exists")

class PullException(val problem: PullProblem, detail: String? = null) : Exception(detail ?: problem.name)

private val TRANSLIT = mapOf(
    'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "e", 'ж' to "zh", 'з' to "z", 'и' to "i",
    'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t",
    'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "c", 'ч' to "ch", 'ш' to "sh", 'щ' to "sch", 'ъ' to "", 'ы' to "y", 'ь' to "",
    'э' to "e", 'ю' to "yu", 'я' to "ya",
)

/** Имя новой ветки по теме коммита: `dsh/` и тема латиницей через «-», не длиннее 40 символов после префикса. */
fun branchSlug(subject: String): String {
    val latin = subject.lowercase().map { ch -> TRANSLIT[ch] ?: ch.toString() }.joinToString("")
    val slug = latin.replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).trimEnd('-')
    return "dsh/" + slug.ifEmpty { "changes" }
}

/** Что не так с именем ветки (правила `git check-ref-format`); null — годится. */
enum class BranchNameProblem { CHARS, FORM, IS_BASE }

fun branchNameProblem(name: String, base: String): BranchNameProblem? = when {
    name.isEmpty() -> null
    !Regex("^[A-Za-z0-9._/-]+$").matches(name) -> BranchNameProblem.CHARS
    name.startsWith("-") || name.startsWith("/") || name.startsWith(".") || name.endsWith("/") || name.endsWith(".") ||
        ".." in name || "//" in name || "/." in name || name.endsWith(".lock") || name.length > 100 -> BranchNameProblem.FORM
    name == base -> BranchNameProblem.IS_BASE
    else -> null
}

/** Почему отправка не удалась — у каждой причины своё объяснение пользователю. */
enum class PushProblem { NEED_LOGIN, NOT_GITHUB, UNSAFE_CONFIG, DETACHED, REJECTED, AUTH, OTHER }

class PushException(val problem: PushProblem, detail: String? = null) : Exception(detail ?: problem.name)

/** Вход в GitHub для отправки из «Изменений»: тот же лист, что в «Настройках». */
interface FilesGitHub {
    fun signedIn(): Boolean
    suspend fun begin(): Result<com.dsh.core.designsystem.kit.DeviceCodeView>
    suspend fun await(): Result<String>
    fun errorOf(t: Throwable): com.dsh.core.designsystem.kit.DeviceSignInError
}

/** Путь [file] от корня [root] через `/`; пустая строка — сам корень. */
internal fun relPath(root: File, file: File): String =
    file.absolutePath.removePrefix(root.absolutePath).trimStart('/', '\\').replace('\\', '/')

/** Папки, которые не показываем в недавних и в поиске: служебные и сборочные. */
internal val SkipDirs = setOf(".git", "build", "node_modules", ".gradle", ".idea", ".cache", "__pycache__", ".venv")

/** Итог обхода дерева проекта с признаком усечения при достижении лимита файлов или папок (DSH-115). */
internal data class WalkFilesResult(val files: List<File>, val capped: Boolean)

/**
 * Обход проекта (без служебных папок), не больше [limit] файлов и [maxDirs] папок. В ссылки на папки не заходит
 * (G-30). Возвращает [WalkFilesResult] с точным флагом усечения `capped` (DSH-115).
 */
internal fun walkFilesTracked(root: File, limit: Int = 4000, maxDirs: Int = 20_000): WalkFilesResult {
    val out = ArrayList<File>()
    val stack = ArrayDeque<File>().apply { add(root) }
    var dirs = 0
    var capped = false
    while (stack.isNotEmpty()) {
        if (out.size >= limit || dirs >= maxDirs) {
            capped = true
            break
        }
        dirs++
        val dir = stack.removeLast()
        val kids = dir.listFiles() ?: continue
        for (f in kids) {
            if (java.nio.file.Files.isSymbolicLink(f.toPath())) continue
            if (f.isDirectory) {
                if (f.name !in SkipDirs) stack.add(f)
            } else {
                if (out.size >= limit) {
                    capped = true
                    break
                }
                out.add(f)
            }
        }
    }
    return WalkFilesResult(out, capped)
}

internal fun walkFiles(root: File, limit: Int = 4000, maxDirs: Int = 20_000): List<File> =
    walkFilesTracked(root, limit, maxDirs).files

/**
 * Удалить файл или папку целиком, не заходя в символические ссылки: ссылка удаляется как ссылка.
 * При заданном [root] отказывает в удалении самого корня или пути за пределами [root] (включая через промежуточные симлинки).
 * @return true, если пути больше нет.
 */
internal fun deleteTree(file: File, root: File? = null): Boolean {
    if (root != null) {
        val parent = file.parentFile ?: return false
        if (!WorkspacePathGuard.contains(root, parent, allowRoot = true)) return false
        if (!WorkspacePathGuard.isSafeSegment(file.name)) return false
        if (!WorkspacePathGuard.isSymlink(file) && !WorkspacePathGuard.contains(root, file, allowRoot = false)) return false
    }
    val target = file.toPath()
    val noFollow = java.nio.file.LinkOption.NOFOLLOW_LINKS
    if (!java.nio.file.Files.exists(target, noFollow)) return true
    return runCatching {
        if (java.nio.file.Files.isDirectory(target, noFollow)) {
            // walkFileTree по умолчанию не ходит по ссылкам: ссылка приходит в visitFile как обычный файл.
            java.nio.file.Files.walkFileTree(target, object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
                override fun visitFile(path: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes) =
                    java.nio.file.FileVisitResult.CONTINUE.also { java.nio.file.Files.deleteIfExists(path) }

                override fun visitFileFailed(path: java.nio.file.Path, exc: java.io.IOException) =
                    java.nio.file.FileVisitResult.CONTINUE.also { java.nio.file.Files.deleteIfExists(path) }

                override fun postVisitDirectory(dir: java.nio.file.Path, exc: java.io.IOException?) =
                    java.nio.file.FileVisitResult.CONTINUE.also { java.nio.file.Files.deleteIfExists(dir) }
            })
        } else {
            java.nio.file.Files.deleteIfExists(target)
        }
        !java.nio.file.Files.exists(target, noFollow)
    }.getOrDefault(false)
}

/** Единый компаратор сортировки каталога по предвычисленным полям [SafeChildStat] без повторных syscall. */
internal val SAFE_CHILD_COMPARATOR: Comparator<SafeChildStat> =
    compareBy<SafeChildStat>({ !it.isDirectory }, { it.isHidden }, { it.lowerName })

/**
 * Содержимое папки: сначала папки, потом файлы, скрытые — в конце; по имени без учёта регистра.
 * Папки-симлинки (и при заданном [root] любые выходы за пределы [root] / симлинки) исключаются.
 */
internal fun listDir(dir: File, root: File? = null): List<File> {
    val children = WorkspacePathGuard.listSafeChildren(root, dir)
        .filterTo(ArrayList()) { it.file.name != ".git" }
    children.sortWith(SAFE_CHILD_COMPARATOR)
    return children.map { it.file }
}

/** Похоже ли содержимое на текст: нет нулевых байтов в начале файла. */
internal fun looksText(file: File): Boolean = runCatching {
    file.inputStream().use { input ->
        val buf = ByteArray(8192)
        val n = input.read(buf)
        (0 until maxOf(n, 0)).none { buf[it] == 0.toByte() }
    }
}.getOrDefault(false)

internal val ImageExt = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")

/** Текст файла для просмотра: строки и признак «показано не всё». */
internal data class ViewText(val lines: List<String>, val truncated: Boolean)

/**
 * Начало текстового файла для просмотра с пределами (G-01): не больше [maxLines] строк, строка длиннее
 * [maxLineChars] обрезается с «…», всего не больше [maxChars] символов и не дальше [maxRead] прочитанных.
 * Читается посимвольно: минифицированный `bundle.min.js` (мегабайты одной строкой) не попадает в память
 * целиком, а ширина текста остаётся в пределах, которые Compose может измерить.
 */
internal fun readViewText(
    file: File,
    root: File,
    maxLines: Int = MAX_VIEW_LINES,
    maxLineChars: Int = MAX_VIEW_LINE_CHARS,
    maxChars: Int = MAX_VIEW_CHARS,
    maxRead: Long = MAX_VIEW_READ,
): ViewText {
    if (!WorkspacePathGuard.isSafeTarget(file, root)) return ViewText(emptyList(), truncated = false)
    val lines = ArrayList<String>()
    val line = StringBuilder()
    var cut = false
    var kept = 0
    var read = 0L
    fun finish() {
        lines += if (cut) line.append('…').toString() else line.toString()
        line.setLength(0)
        cut = false
    }
    file.bufferedReader().use { reader ->
        val buf = CharArray(8192)
        while (true) {
            val n = reader.read(buf)
            if (n < 0) break
            for (i in 0 until n) {
                val ch = buf[i]
                if (lines.size >= maxLines || kept >= maxChars || read >= maxRead) {
                    if (line.isNotEmpty() || cut) finish()
                    return ViewText(lines, truncated = true)
                }
                read++
                when {
                    ch == '\n' -> finish()
                    ch == '\r' -> Unit
                    line.length < maxLineChars -> { line.append(ch); kept++ }
                    else -> cut = true
                }
            }
        }
    }
    if (line.isNotEmpty() || cut) finish()
    return ViewText(lines, truncated = false)
}

internal const val MAX_VIEW_LINES = 3000
internal const val MAX_VIEW_LINE_CHARS = 2000
internal const val MAX_VIEW_CHARS = 256 * 1024
internal const val MAX_VIEW_READ = 8L * 1024 * 1024

/** Длинная сторона превью картинки: экран телефона, с запасом на xxxhdpi. */
internal const val PREVIEW_MAX_SIDE = 2048

/** Степень двойки, при которой длинная сторона картинки не больше [maxSide]; размер неизвестен — 1. */
internal fun previewSampleSize(width: Int, height: Int, maxSide: Int): Int {
    var sample = 1
    val longest = maxOf(width, height)
    if (longest <= 0) return 1
    while (longest / sample > maxSide) sample *= 2
    return sample
}

/** Больше — не правится в приложении (поле ввода на телефоне с таким не справится). */
const val MAX_EDIT_BYTES = 1L shl 20

/** Отпечаток файла: размер (`first`), mtime (`second`) и SHA-256 байтов для детекции равноразмерных правок с тем же mtime (DSH-022). */
data class FileStamp(val first: Long, val second: Long, val sha256: String)

/**
 * Файл, открытый для правки: текст (переводы строк — `\n`), признак CRLF, отпечаток (включая SHA-256)
 * и исходный текст с оригинальными окончаниями строк для сохранения смешанных файлов (DSH-022, DSH-023).
 */
data class EditDoc(
    val text: String,
    val crlf: Boolean,
    val stamp: FileStamp,
    val originalRaw: String = "",
)

/** Почему файл нельзя править. */
enum class EditProblem { TOO_BIG, NOT_TEXT, UNREADABLE }

class EditException(val problem: EditProblem) : Exception(problem.name)

private fun sha256Bytes(bytes: ByteArray): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

internal fun stampOf(file: File, preloadedBytes: ByteArray? = null): FileStamp {
    val bytes = preloadedBytes ?: runCatching {
        if (file.isFile && file.length() <= MAX_EDIT_BYTES) file.readBytes() else ByteArray(0)
    }.getOrDefault(ByteArray(0))
    return FileStamp(file.length(), file.lastModified(), sha256Bytes(bytes))
}

/** Открыть для правки: только обычный файл внутри [root], строгий UTF-8 до [MAX_EDIT_BYTES]. */
internal fun openForEdit(file: File, root: File): Result<EditDoc> = runCatching {
    if (!WorkspacePathGuard.isSafeTarget(file, root) || !file.isFile) throw EditException(EditProblem.UNREADABLE)
    if (file.length() > MAX_EDIT_BYTES) throw EditException(EditProblem.TOO_BIG)
    val bytes = runCatching { file.readBytes() }.getOrElse { throw EditException(EditProblem.UNREADABLE) }
    val stamp = stampOf(file, bytes)
    val raw = strictText(bytes) ?: throw EditException(EditProblem.NOT_TEXT)
    val crlf = raw.contains("\r\n")
    EditDoc(if (crlf) raw.replace("\r\n", "\n") else raw, crlf, stamp, originalRaw = raw)
}

/** Текст в строгом UTF-8 без нулевых байтов, иначе null (двоичный файл или другая кодировка). */
internal fun strictText(bytes: ByteArray): String? {
    if (bytes.any { it == 0.toByte() }) return null
    val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
    return runCatching { decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrNull()
}

/** Итог сохранения: записано (новый отпечаток) или файл изменили извне после открытия. */
sealed interface SaveResult {
    data class Saved(val stamp: FileStamp, val savedRaw: String = "") : SaveResult
    data object Conflict : SaveResult
}

/**
 * Восстановить исходные окончания строк при сохранении:
 * - в однородном CRLF-файле все строки получают `\r\n`;
 * - в смешанном файле выравниваются общий неизменённый префикс и суффикс по строкам,
 *   чтобы вставка или удаление строк в начале/середине не сдвигали окончания несвязанных строк (DSH-023).
 */
internal fun formatLineEndingsForSave(editedNormalized: String, crlf: Boolean, originalRaw: String?): String {
    val norm = editedNormalized.replace("\r\n", "\n")
    if (!crlf) return norm
    if (originalRaw.isNullOrEmpty()) return norm.replace("\n", "\r\n")
    // Парсим исходные строки с переводами строк: список (текст строки, была ли \r\n).
    val origLines = ArrayList<Pair<String, Boolean>>()
    var lineStart = 0
    var idx = 0
    while (idx < originalRaw.length) {
        if (originalRaw[idx] == '\r' && idx + 1 < originalRaw.length && originalRaw[idx + 1] == '\n') {
            origLines += originalRaw.substring(lineStart, idx) to true
            idx += 2
            lineStart = idx
        } else if (originalRaw[idx] == '\n') {
            origLines += originalRaw.substring(lineStart, idx) to false
            idx++
            lineStart = idx
        } else {
            idx++
        }
    }
    val hasCrlf = origLines.any { it.second }
    val hasLf = origLines.any { !it.second }
    if (hasCrlf && !hasLf) return norm.replace("\n", "\r\n")
    if (!hasCrlf) return norm

    val editedLines = ArrayList<String>()
    var eStart = 0
    for (i in norm.indices) {
        if (norm[i] == '\n') {
            editedLines += norm.substring(eStart, i)
            eStart = i + 1
        }
    }
    val tail = norm.substring(eStart)
    val defaultCrlf = origLines.count { it.second } >= origLines.count { !it.second }

    // Выравнивание общего префикса и общего суффикса неизменённых строк (DSH-023).
    val minSize = minOf(origLines.size, editedLines.size)
    var prefix = 0
    while (prefix < minSize && origLines[prefix].first == editedLines[prefix]) {
        prefix++
    }
    var suffix = 0
    val maxSuffix = minSize - prefix
    while (suffix < maxSuffix &&
        origLines[origLines.size - 1 - suffix].first == editedLines[editedLines.size - 1 - suffix]
    ) {
        suffix++
    }
    val origMiddleEnd = origLines.size - suffix
    val editMiddleEnd = editedLines.size - suffix
    val sb = StringBuilder(norm.length + editedLines.size)
    for (i in editedLines.indices) {
        sb.append(editedLines[i])
        val useCrlf = when {
            i < prefix -> origLines[i].second
            i >= editMiddleEnd -> origLines[origLines.size - (editedLines.size - i)].second
            else -> {
                val origPos = prefix + (i - prefix)
                if (origPos < origMiddleEnd) origLines[origPos].second else defaultCrlf
            }
        }
        if (useCrlf) sb.append("\r\n") else sb.append('\n')
    }
    sb.append(tail)
    return sb.toString()
}

/**
 * Записать [text] атомарно (временный файл рядом и переименование), с прежними переводами строк,
 * проверкой лимита [MAX_EDIT_BYTES] до записи (DSH-104) и проверкой SHA-256 отпечатка (DSH-022).
 */
internal fun saveEdit(
    file: File,
    text: String,
    crlf: Boolean,
    expected: FileStamp?,
    root: File,
    force: Boolean = false,
    originalRaw: String? = null,
): Result<SaveResult> = runCatching {
    if (!WorkspacePathGuard.isSafeTarget(file, root)) throw EditException(EditProblem.UNREADABLE)
    if (!force && expected != null && (!file.exists() || stampOf(file) != expected)) return@runCatching SaveResult.Conflict
    val out = formatLineEndingsForSave(text, crlf, originalRaw)
    val outBytes = out.toByteArray(Charsets.UTF_8)
    if (outBytes.size.toLong() > MAX_EDIT_BYTES) throw EditException(EditProblem.TOO_BIG)
    val exec = file.canExecute()
    val tmp = File(file.parentFile, ".${file.name}.dsh-edit-${System.nanoTime()}")
    try {
        java.io.FileOutputStream(tmp).use { it.write(outBytes); it.fd.sync() }
        if (exec) tmp.setExecutable(true)
        if (!tmp.renameTo(file)) error("cannot replace ${file.name}")
    } finally {
        tmp.delete()
    }
    SaveResult.Saved(stampOf(file, outBytes), out)
}
/** Совпадения [query] в [text] без учёта регистра (начала, не пересекаются). */
internal fun findAll(text: String, query: String): List<Int> {
    if (query.isEmpty()) return emptyList()
    val out = ArrayList<Int>()
    var i = text.indexOf(query, ignoreCase = true)
    while (i >= 0) { out += i; i = text.indexOf(query, i + query.length, ignoreCase = true) }
    return out
}

/** Заменить все совпадения [query] на [replacement]; итог и сколько заменено. */
internal fun replaceAll(text: String, query: String, replacement: String): Pair<String, Int> {
    val m = findAll(text, query)
    if (m.isEmpty()) return text to 0
    val sb = StringBuilder()
    var p = 0
    for (i in m) { sb.append(text, p, i).append(replacement); p = i + query.length }
    sb.append(text, p, text.length)
    return sb.toString() to m.size
}

/** Фрагменты диффа: каждый начинается заголовком `@@`. */
internal fun hunksOf(rows: List<DiffRow>): List<List<DiffRow>> {
    val out = ArrayList<MutableList<DiffRow>>()
    for (r in rows) if (r is DiffRow.Hunk) out += mutableListOf<DiffRow>(r) else out.lastOrNull()?.add(r)
    return out
}

/** Диапазоны строк старой и новой версий из заголовка `@@ -oldStart,oldCount +newStart,newCount @@`. */
internal data class HunkRange(val oldStart: Int, val oldCount: Int, val newStart: Int, val newCount: Int)

private val HUNK_HEADER_RE = Regex("""^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@""")

/** Разобрать оба диапазона заголовка ханка; при неверном формате — null. */
internal fun parseHunkHeader(header: String): HunkRange? {
    val m = HUNK_HEADER_RE.find(header) ?: return null
    return HunkRange(
        oldStart = m.groupValues[1].toIntOrNull() ?: return null,
        oldCount = m.groupValues[2].ifEmpty { "1" }.toIntOrNull() ?: return null,
        newStart = m.groupValues[3].toIntOrNull() ?: return null,
        newCount = m.groupValues[4].ifEmpty { "1" }.toIntOrNull() ?: return null,
    )
}

/** Начало и число строк фрагмента в новой версии (`+c,d`); нет заголовка — null. */
internal fun hunkNewRange(header: String): Pair<Int, Int>? =
    parseHunkHeader(header)?.let { it.newStart to it.newCount }

/**
 * Текст [text] (переводы строк — `\n`) с отменённым фрагментом [hunk]: его новые строки (контекст и «+»)
 * заменяются старыми (контекст и «−»).
 *
 * Проверяет оба счётчика (`oldSide.size == oldCount && newSide.size == newCount`, защищая от обрезки на
 * `MAX_LINES = 2000`), требует пустой файл для `+0,0` и сохраняет признак `\ No newline at end of file`.
 * Возвращает `null`, если файл уже не совпадает с диффом или ханк обрезан.
 */
internal fun revertHunk(text: String, hunk: List<DiffRow>): String? {
    val header = hunk.firstOrNull() as? DiffRow.Hunk ?: return null
    val range = parseHunkHeader(header.text) ?: return null
    val lines = hunk.filterIsInstance<DiffRow.Line>()
    val newSide = lines.filter { it.sign != '-' }.map { it.text }
    val oldSide = lines.filter { it.sign != '+' }.map { it.text }
    if (oldSide.size != range.oldCount || newSide.size != range.newCount) return null

    val hadTrailingNewline = text.endsWith('\n')
    val logical: MutableList<String> = when {
        text.isEmpty() -> mutableListOf()
        hadTrailingNewline -> text.dropLast(1).split('\n').toMutableList()
        else -> text.split('\n').toMutableList()
    }

    val from = when {
        range.newStart == 0 && range.newCount == 0 -> {
            if (text.isNotEmpty()) return null
            0
        }
        range.newCount == 0 -> range.newStart
        else -> range.newStart - 1
    }
    if (from < 0 || from + range.newCount > logical.size) return null
    if (logical.subList(from, from + range.newCount) != newSide) return null

    val touchesEndOfFile = from + range.newCount == logical.size
    repeat(range.newCount) { logical.removeAt(from) }
    logical.addAll(from, oldSide)
    if (logical.isEmpty()) return ""

    val noNewlines = hunk.filterIsInstance<DiffRow.NoNewline>().map { it.side }.toSet()
    val resultTrailingNewline = when {
        !touchesEndOfFile -> hadTrailingNewline
        '-' in noNewlines || ' ' in noNewlines -> false
        '+' in noNewlines -> true
        range.newStart == 0 && range.newCount == 0 -> true
        else -> hadTrailingNewline
    }
    return logical.joinToString("\n") + if (resultTrailingNewline) "\n" else ""
}

