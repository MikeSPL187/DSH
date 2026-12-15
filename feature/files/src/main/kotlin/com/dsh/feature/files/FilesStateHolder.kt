package com.dsh.feature.files

import android.content.res.Resources
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Состояние загрузки текущей открытой директории (единый источник для заголовка и списка). */
internal sealed interface DirLoadState {
    data object Loading : DirLoadState
    data class Loaded(val entries: List<DirectoryEntry>) : DirLoadState
    data object Error : DirLoadState
}

/** Что открыто в стеке экрана «Файлы». */
internal sealed interface Entry {
    data class Dir(val path: String) : Entry
    data class Doc(val path: String) : Entry
    data class Diff(val path: String) : Entry
    /** Правка файла. */
    data class Edit(val path: String) : Entry
    data object Changes : Entry
    data object DiffReview : Entry
    data object Search : Entry
    /** Вся история ветки. */
    data object Log : Entry
    /** Коммит: шапка, «Спросить DSH», файлы. */
    data class Commit(val info: CommitInfo) : Entry
    /** Разница файла в коммите. */
    data class CommitDiff(val info: CommitInfo, val file: CommitFile) : Entry
    /** Экран разрешения конфликтов слияния (`58-3`). */
    data class MergeConflict(val path: String) : Entry
}

/** Черновик формы PR, сохраняемый при переходе на экран входа GitHub и обратно (DSH-166). */
internal data class PullDraft(
    val branch: String,
    val base: String,
    val title: String,
    val body: String,
    val draft: Boolean,
)

/** Открытый лист. */
internal sealed interface Sheet {
    data class Actions(val path: String, val knownIsDirectory: Boolean? = null) : Sheet
    data object Add : Sheet
    data class Rename(val path: String) : Sheet
    data class Delete(val path: String) : Sheet
    data class NewItem(val folder: Boolean) : Sheet
    data object Clone : Sheet
    data class Commit(val info: GitInfo) : Sheet
    /** Вход в GitHub; после входа — сразу действие, ради которого он понадобился. */
    data object GitHubLogin : Sheet
    /** Новая ветка для неотправленных коммитов. */
    data class Branch(val suggested: String, val base: String) : Sheet
    /** Запрос на слияние из текущей ветки. */
    data class Pull(val state: BranchState) : Sheet
    /** Выйти из правки без сохранения? */
    data object EditDiscard : Sheet
    /** Файл изменился извне, пока его правили. */
    data object EditConflict : Sheet
    /** Диагностики LSP в текущем файле. */
    data object EditDiagnostics : Sheet
    /** Структура файла (Outline). */
    data object EditOutline : Sheet
    /** Выбор определения символа (Go to Definition). */
    data class EditDefinitions(val targets: List<DefinitionTarget>) : Sheet
    /** Ветки, Pull (FF-only) и Git Worktrees. */
    data object BranchesWorktrees : Sheet
}

/** Картинки и PDF не правятся текстом; остальное решает [openForEdit] (не текст — честное объяснение). */
internal val NOT_EDITABLE = setOf(
    "png", "jpg", "jpeg", "webp", "gif", "bmp", "ico", "pdf",
    "zip", "gz", "tgz", "jar", "apk", "aar", "so", "class", "jks", "keystore",
)

internal fun editable(path: String): Boolean =
    path.substringAfterLast('.', "").lowercase() !in NOT_EDITABLE

/**
 * Состояние навигации, редактора и фоновых операций экрана «Файлы».
 * Гарантирует проверку `editor.dirty` и отправку `LSP didClose` при выходе, смене вкладки или закрытии экрана.
 */
@Stable
internal class FilesStateHolder(
    initialTab: Int,
    private val scope: CoroutineScope,
    private val root: File,
    private val onClose: () -> Unit,
    private val onToast: (String) -> Unit,
    private val resources: Resources,
) {
    var tab by mutableIntStateOf(initialTab)
    var stack by mutableStateOf(
        listOf<Entry>(
            when (initialTab) {
                0 -> Entry.Dir("")
                2 -> Entry.Log
                else -> Entry.Changes
            },
        ),
    )
    var forward by mutableStateOf(true)
    var query by mutableStateOf("")
    var sheet by mutableStateOf<Sheet?>(null)
    var tick by mutableIntStateOf(0)

    val editor = FileEditor()
    var pendingJumpTarget by mutableStateOf<Triple<String, Int, Int>?>(null)
    var pendingTabSwitch by mutableStateOf<Int?>(null)
    var pendingOpenSearch by mutableStateOf(false)
    var pendingOpenDiffReview by mutableStateOf(false)
    var reverting by mutableStateOf(false)
    var staging by mutableStateOf(false)
    var pulling by mutableStateOf(false)
    var outlineSymbols by mutableStateOf<List<OutlineSymbol>>(emptyList())
    var outlineBusy by mutableStateOf(false)
    var defBusy by mutableStateOf(false)
    var pushing by mutableStateOf(false)
    var loginTick by mutableIntStateOf(0)
    var afterLogin by mutableStateOf<(() -> Unit)?>(null)
    /** Сохранённый черновик формы PR при переходе в Sheet.GitHubLogin и обратно (DSH-166). */
    var pullDraft by mutableStateOf<PullDraft?>(null)

    private var openLspDocPath: String? = null
    private var outlineJob: kotlinx.coroutines.Job? = null
    private var defJob: kotlinx.coroutines.Job? = null

    fun cancelCodeIntelJobs() {
        outlineJob?.cancel()
        outlineJob = null
        defJob?.cancel()
        defJob = null
        outlineBusy = false
        defBusy = false
    }

    fun trackOutlineJob(job: kotlinx.coroutines.Job) {
        outlineJob?.cancel()
        outlineJob = job
    }

    fun trackDefJob(job: kotlinx.coroutines.Job) {
        defJob?.cancel()
        defJob = job
    }

    fun file(path: String): File? =
        WorkspacePathGuard.resolveInside(root, path, allowRoot = path.isEmpty())

    fun refresh() {
        tick++
    }

    fun push(e: Entry) {
        forward = true
        if (e is Entry.Edit) openLspDocPath = e.path
        stack = stack + e
    }

    fun closeActiveDocument(codeIntel: FilesCodeIntel?, detached: Boolean = false) {
        cancelCodeIntelJobs()
        val leaving = (stack.lastOrNull() as? Entry.Edit)?.path ?: openLspDocPath ?: return
        openLspDocPath = null
        if (codeIntel == null) return
        val runner = if (detached) CoroutineScope(SupervisorJob() + Dispatchers.IO) else scope
        runner.launch { runSuspendCatching { codeIntel.closeDocument(leaving) } }
    }

    fun clearPendingNavigation() {
        pendingJumpTarget = null
        pendingTabSwitch = null
        pendingOpenSearch = false
        pendingOpenDiffReview = false
    }

    fun pop(codeIntel: FilesCodeIntel?, force: Boolean = false) {
        if (!force && stack.lastOrNull() is Entry.Edit && editor.dirty) {
            clearPendingNavigation()
            sheet = Sheet.EditDiscard
            return
        }
        val wasEdit = stack.lastOrNull() is Entry.Edit
        if (wasEdit) {
            closeActiveDocument(codeIntel)
        }
        if (stack.size <= 1) {
            if (wasEdit) editor.close()
            onClose()
        } else {
            forward = false
            val nextStack = stack.dropLast(1)
            stack = nextStack
            // При возврате по стеку на предыдущий Entry.Edit синхронизируем editor, иначе закрываем editor (DSH-021, DSH-102).
            val nextTop = nextStack.lastOrNull()
            if (nextTop is Entry.Edit) {
                if (editor.path != nextTop.path) {
                    editor.reset(nextTop.path)
                }
                openLspDocPath = nextTop.path
            } else if (wasEdit) {
                editor.close()
            }
        }
    }

    fun edit(path: String, codeIntel: FilesCodeIntel? = null) {
        cancelCodeIntelJobs()
        if (openLspDocPath != null && openLspDocPath != path) {
            closeActiveDocument(codeIntel)
        }
        editor.reset(path)
        openLspDocPath = path
        push(Entry.Edit(path))
    }

    fun editAtHit(path: String, hit: TextHit, searchQuery: String, codeIntel: FilesCodeIntel? = null) {
        cancelCodeIntelJobs()
        if (openLspDocPath != null && openLspDocPath != path) {
            closeActiveDocument(codeIntel)
        }
        editor.reset(path)
        editor.findAtLine(
            query = searchQuery,
            line = hit.line,
            colStart = hit.colStart,
            snippet = hit.snippet,
            snippetStart = hit.start,
        )
        openLspDocPath = path
        push(Entry.Edit(path))
    }

    fun jumpToTarget(target: DefinitionTarget, codeIntel: FilesCodeIntel?, force: Boolean = false) {
        val current = editor.path
        if (current == target.relativePath && stack.lastOrNull() is Entry.Edit) {
            editor.jumpTo(target.line, target.col)
            return
        }
        if (!force && stack.lastOrNull() is Entry.Edit && editor.dirty) {
            clearPendingNavigation()
            pendingJumpTarget = Triple(target.relativePath, target.line, target.col)
            sheet = Sheet.EditDiscard
            return
        }
        closeActiveDocument(codeIntel)
        editor.reset(target.relativePath)
        editor.jumpToAfterLoad(target.line, target.col)
        openLspDocPath = target.relativePath
        push(Entry.Edit(target.relativePath))
    }

    fun setTab(i: Int, codeIntel: FilesCodeIntel?, force: Boolean = false) {
        if (!force && stack.lastOrNull() is Entry.Edit && editor.dirty) {
            clearPendingNavigation()
            pendingTabSwitch = i
            sheet = Sheet.EditDiscard
            return
        }
        if (stack.lastOrNull() is Entry.Edit) {
            closeActiveDocument(codeIntel)
            editor.close()
        }
        tab = i
        forward = true
        stack = listOf(
            when (i) {
                0 -> Entry.Dir("")
                2 -> Entry.Log
                else -> Entry.Changes
            },
        )
    }

    fun openSearch(codeIntel: FilesCodeIntel?, force: Boolean = false) {
        if (stack.lastOrNull() == Entry.Search) return
        if (!force && stack.lastOrNull() is Entry.Edit && editor.dirty) {
            clearPendingNavigation()
            pendingOpenSearch = true
            sheet = Sheet.EditDiscard
            return
        }
        if (stack.lastOrNull() is Entry.Edit) {
            closeActiveDocument(codeIntel)
            editor.close()
        }
        query = ""
        push(Entry.Search)
    }

    fun openDiffReview(codeIntel: FilesCodeIntel?, force: Boolean = false) {
        if (stack.lastOrNull() == Entry.DiffReview) return
        if (!force && stack.lastOrNull() is Entry.Edit && editor.dirty) {
            clearPendingNavigation()
            pendingOpenDiffReview = true
            sheet = Sheet.EditDiscard
            return
        }
        setTab(1, codeIntel, force = true)
        if (tab == 1 && stack.lastOrNull() != Entry.DiffReview) {
            push(Entry.DiffReview)
        }
    }

    fun applyPathChanged(oldPath: String, newPath: String?, codeIntel: FilesCodeIntel?) {
        stack = stack.mapNotNull { entry ->
            when (entry) {
                is Entry.Dir -> if (entry.path.isEmpty()) entry else rewritePathOnChange(entry.path, oldPath, newPath)?.let { Entry.Dir(it) }
                is Entry.Doc -> rewritePathOnChange(entry.path, oldPath, newPath)?.let { Entry.Doc(it) }
                is Entry.Diff -> rewritePathOnChange(entry.path, oldPath, newPath)?.let { Entry.Diff(it) }
                is Entry.Edit -> rewritePathOnChange(entry.path, oldPath, newPath)?.let { Entry.Edit(it) }
                is Entry.MergeConflict -> rewritePathOnChange(entry.path, oldPath, newPath)?.let { Entry.MergeConflict(it) }
                else -> entry
            }
        }.ifEmpty { listOf(Entry.Dir("")) }
        val activeEditorPath = editor.path
        if (activeEditorPath != null) {
            val nextEditorPath = rewritePathOnChange(activeEditorPath, oldPath, newPath)
            when {
                nextEditorPath == null -> {
                    closeActiveDocument(codeIntel)
                    editor.close()
                }
                nextEditorPath != activeEditorPath -> {
                    closeActiveDocument(codeIntel)
                    editor.path = nextEditorPath
                    openLspDocPath = nextEditorPath
                }
            }
        }
    }

    fun saveEditor(force: Boolean = false, then: () -> Unit = {}) {
        val path = editor.path ?: return
        val doc = editor.doc ?: return
        val target = file(path) ?: return
        if (editor.saving) return
        val gen = editor.docGeneration
        editor.saving = true
        val text = editor.value.text
        val savedText = resources.getString(R.string.fe_saved)
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                saveEdit(target, text, doc.crlf, doc.stamp, root = root, force = force, originalRaw = doc.originalRaw)
            }
            // Запоздалый ответ от уже закрытого/переоткрытого документа не должен трогать текущий редактор (DSH-102).
            if (editor.path != path || editor.docGeneration != gen || (stack.lastOrNull() as? Entry.Edit)?.path != path) {
                if (r.isSuccess) refresh()
                return@launch
            }
            editor.saving = false
            r.onSuccess { res ->
                when (res) {
                    is SaveResult.Saved -> {
                        editor.doc = doc.copy(text = text, stamp = res.stamp, originalRaw = res.savedRaw)
                        onToast(savedText)
                        refresh()
                        // Переходим/выходим только если текст документа не изменился за время записи (DSH-103).
                        if (editor.value.text == text && !editor.dirty) {
                            then()
                        }
                    }
                    SaveResult.Conflict -> sheet = Sheet.EditConflict
                }
            }.onFailure { err ->
                val msg = if ((err as? EditException)?.problem == EditProblem.TOO_BIG) {
                    resources.getString(R.string.fe_too_big)
                } else {
                    resources.getString(R.string.fe_save_failed, err.message.orEmpty())
                }
                onToast(msg)
            }
        }
    }

    fun resolvePendingAfterDiscardOrSave(codeIntel: FilesCodeIntel?) {
        val nextTab = pendingTabSwitch
        val nextJump = pendingJumpTarget
        val nextSearch = pendingOpenSearch
        val nextDiffReview = pendingOpenDiffReview
        clearPendingNavigation()
        when {
            nextDiffReview -> openDiffReview(codeIntel, force = true)
            nextSearch -> openSearch(codeIntel, force = true)
            nextTab != null -> setTab(nextTab, codeIntel, force = true)
            nextJump != null -> jumpToTarget(DefinitionTarget(nextJump.first, nextJump.second, nextJump.third), codeIntel, force = true)
            else -> pop(codeIntel, force = true)
        }
    }

    fun needLogin(then: () -> Unit) {
        afterLogin = then
        sheet = Sheet.GitHubLogin
    }

    fun openPull(git: FilesGit?) {
        val g = git ?: return
        scope.launch {
            runSuspendCatching { g.branchState() }.getOrNull()
                ?.takeIf { it.branch != it.base }
                ?.let { sheet = Sheet.Pull(it) }
        }
    }

    fun doPush(git: FilesGit?, gitHub: FilesGitHub?, pushMsgs: PushMessages, thenPull: Boolean = false) {
        val g = git ?: return
        if (pushing) return
        pushing = true
        scope.launch {
            runSuspendCatching { g.push() }
                .getOrElse { Result.failure(it) }
                .onSuccess { target ->
                    onToast(pushMsgs.pushed(target))
                    refresh()
                    if (thenPull) openPull(g)
                }
                .onFailure { e ->
                    val problem = (e as? PushException)?.problem ?: PushProblem.OTHER
                    if (problem == PushProblem.NEED_LOGIN && gitHub != null) needLogin { doPush(g, gitHub, pushMsgs, thenPull) }
                    else onToast(pushMsgs.of(problem, e.message.orEmpty()))
                }
            pushing = false
        }
    }
}

/** Обновить относительный путь при переименовании (`newPath != null`) или удалении (`newPath == null`) файла/папки. */
internal fun rewritePathOnChange(path: String, oldPath: String, newPath: String?): String? {
    if (oldPath.isEmpty()) return path
    return when {
        path == oldPath -> newPath
        path.startsWith("$oldPath/") -> newPath?.let { "$it/${path.removePrefix("$oldPath/")}" }
        else -> path
    }
}
