package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSheetHint
import com.dsh.core.designsystem.DshSheetItem
import com.dsh.core.designsystem.DshSheetList
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSourceTiles
import com.dsh.core.designsystem.kit.DeviceSignInSheetBody
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun ColumnScope.SheetBody(
    sheet: Sheet,
    root: File,
    changed: Map<String, GitChange>,
    file: (String) -> File?,
    onDone: () -> Unit,
    onSheet: (Sheet) -> Unit,
    git: FilesGit?,
    onAsk: (File) -> Unit,
    onAttach: (File) -> Unit,
    onShare: ((File) -> Unit)?,
    onDownload: ((File) -> Unit)?,
    onImport: (File) -> Unit,
    onToast: (String) -> Unit,
    refresh: () -> Unit,
    currentDir: String,
    commitMessage: (suspend (GitInfo) -> Result<String>)?,
    gitHub: FilesGitHub?,
    afterLogin: () -> Unit,
    pullText: (suspend (List<String>) -> Result<String>)?,
    onMoved: () -> Unit,
    onPullCreated: (PullInfo) -> Unit,
    onPullLogin: (auth: Boolean) -> Unit,
    onPullExists: () -> Unit,
    pullDraft: PullDraft? = null,
    onPullDraftChange: (PullDraft?) -> Unit = {},
    onEditDrop: () -> Unit,
    onEditKeep: () -> Unit,
    onEditReload: () -> Unit,
    onEditOverwrite: () -> Unit,
    onEdit: (String) -> Unit,
    diagnostics: List<EditorDiagnostic>,
    outlineSymbols: List<OutlineSymbol>,
    outlineBusy: Boolean,
    onJumpDiagnostic: (EditorDiagnostic) -> Unit,
    onJumpOutline: (OutlineSymbol) -> Unit,
    onJumpDefinition: (DefinitionTarget) -> Unit,
    onPathChanged: (oldPath: String, newPath: String?) -> Unit = { _, _ -> },
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val resources = LocalContext.current.resources
    when (sheet) {
        Sheet.EditDiscard -> EditDiscardSheet(onEditDrop, onEditKeep)
        Sheet.EditConflict -> EditConflictSheet(onEditReload, onEditOverwrite)
        Sheet.EditDiagnostics -> DiagnosticsSheet(diagnostics, onJumpDiagnostic)
        Sheet.EditOutline -> OutlineSheet(outlineSymbols, outlineBusy, onJumpOutline)
        is Sheet.EditDefinitions -> DefinitionsSheet(sheet.targets, onJumpDefinition)
        Sheet.BranchesWorktrees -> if (git != null) BranchesAndWorktreesSheet(git, onChanged = refresh, onToast = onToast, onDismiss = onDone) else DismissMissing(sheet, onDone)
        is Sheet.Branch -> if (git != null) BranchSheetBody(sheet.suggested, sheet.base, git, onCancel = onDone, onMoved = { onDone(); onMoved() }) else DismissMissing(sheet, onDone)
        is Sheet.Pull -> if (git != null) PullSheetBody(
            state = sheet.state,
            git = git,
            writeText = pullText,
            initialDraft = pullDraft?.takeIf { it.branch == sheet.state.branch && it.base == sheet.state.base },
            onDraftChange = onPullDraftChange,
            onCancel = { onPullDraftChange(null); onDone() },
            onCreated = onPullCreated,
            onNeedLogin = onPullLogin,
            onExists = onPullExists,
            onToast = onToast,
        ) else DismissMissing(sheet, onDone)
        Sheet.GitHubLogin -> if (gitHub != null) {
            DeviceSignInSheetBody(
                begin = gitHub::begin,
                await = gitHub::await,
                errorOf = gitHub::errorOf,
                onSignedIn = { login ->
                    onToast(resources.getString(R.string.fs_gh_signed, login))
                    onDone()
                    afterLogin()
                },
                onToast = onToast,
            )
        } else {
            DismissMissing(sheet, onDone)
        }
        is Sheet.Commit -> {
            if (git != null) CommitSheetBody(
                sheet.info,
                git,
                commitMessage,
                onCancel = onDone,
                onCommitted = { _, subject ->
                    onToast(resources.getString(R.string.fs_cm_done, sheet.info.branch.ifEmpty { "git" }, subject))
                    refresh()
                    onDone()
                },
                onToast = onToast,
            ) else DismissMissing(sheet, onDone)
        }
        is Sheet.Actions -> {
            val f = file(sheet.path)
            if (f == null) {
                DismissMissing(sheet, onDone)
                return
            }
            val meta by produceState<Triple<Boolean, Long, Long>?>(null, f) {
                value = withContext(Dispatchers.IO) { Triple(f.isDirectory, f.length(), f.lastModified()) }
            }
            val isDir = meta?.first ?: sheet.knownIsDirectory ?: false
            val subtitle = when {
                meta == null -> sheet.path
                isDir -> sheet.path
                else -> formatFileMeta(meta!!.second, meta!!.third)
            }
            Row(
                Modifier.padding(start = 4.dp, end = 4.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FileTile(f.name, isDir)
                Column(Modifier.weight(1f)) {
                    Text(f.name, style = Mono.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.5.sp), color = c.t3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            DshSheetList {
                var firstItem = true
                if (!isDir) {
                    DshSheetItem(DshGlyphs.Spark, stringResource(R.string.fs_fa_ask), { onDone(); onAsk(f) }, first = firstItem)
                    firstItem = false
                    DshSheetItem(DshGlyphs.At, stringResource(R.string.fs_fa_attach), { onDone(); onAttach(f) })
                }
                if (!isDir && onDownload != null) DshSheetItem(DshGlyphs.Down, stringResource(R.string.fs_fa_download), { onDone(); onDownload(f) })
                if (!isDir && onShare != null) DshSheetItem(DshGlyphs.Share, stringResource(R.string.fs_fa_share), { onDone(); onShare(f) })
                if (!isDir && editable(sheet.path)) DshSheetItem(DshGlyphs.Code, stringResource(R.string.fe_edit), { onEdit(sheet.path) })
                DshSheetItem(DshGlyphs.Pencil, stringResource(R.string.fs_fa_rename), { onSheet(Sheet.Rename(sheet.path)) }, first = firstItem)
            }
            DshSheetList(Modifier.padding(top = 10.dp)) {
                DshSheetItem(DshGlyphs.Trash, stringResource(R.string.fs_fa_delete), { onSheet(Sheet.Delete(sheet.path)) }, first = true, danger = true)
            }
        }
        Sheet.Add -> {
            DshSheetTitle(stringResource(R.string.fs_add_title))
            DshSourceTiles(
                listOf(
                    DshGlyphs.File to stringResource(R.string.fs_add_file),
                    DshGlyphs.Folder to stringResource(R.string.fs_add_folder),
                    DshGlyphs.Down to stringResource(R.string.fs_add_import),
                    DshGlyphs.Git to stringResource(R.string.fs_add_clone),
                ),
                onClick = { i ->
                    when (i) {
                        0 -> onSheet(Sheet.NewItem(folder = false))
                        1 -> onSheet(Sheet.NewItem(folder = true))
                        2 -> { onDone(); file(currentDir)?.let(onImport) }
                        else -> onSheet(Sheet.Clone)
                    }
                },
                modifier = Modifier.padding(bottom = 4.dp),
            )
            DshSheetHint(stringResource(R.string.fs_add_hint))
        }
        is Sheet.NewItem -> {
            val parentDir = file(currentDir)
            if (parentDir == null) {
                DismissMissing(sheet, onDone)
                return
            }
            var busy by remember(sheet) { mutableStateOf(false) }
            NameForm(
                title = stringResource(if (sheet.folder) R.string.fs_new_folder else R.string.fs_new_file),
                initial = "",
                action = stringResource(R.string.fs_create),
                dir = parentDir,
                busy = busy,
            ) { name ->
                if (busy) return@NameForm
                busy = true
                val rel = if (currentDir.isEmpty()) name else "$currentDir/$name"
                scope.launch {
                    val ok = try {
                        withContext(Dispatchers.IO) {
                            val target = WorkspacePathGuard.resolveInside(root, rel, allowRoot = false)
                            target != null && runCatching { if (sheet.folder) target.mkdirs() else target.createNewFile() }.getOrDefault(false)
                        }
                    } finally {
                        busy = false
                    }
                    when {
                        !ok -> onToast(resources.getString(R.string.fs_create_failed, name))
                        sheet.folder -> { refresh(); onDone() }
                        else -> { refresh(); onEdit(rel) }
                    }
                }
            }
        }
        is Sheet.Rename -> {
            val f = file(sheet.path)
            if (f == null) {
                DismissMissing(sheet, onDone)
                return
            }
            val parent = f.parentFile ?: root
            var busy by remember(sheet) { mutableStateOf(false) }
            NameForm(stringResource(R.string.fs_rename_title), f.name, stringResource(R.string.fs_rename), parent, except = f.name, busy = busy) { name ->
                if (busy) return@NameForm
                busy = true
                scope.launch {
                    val renamedPath = try {
                        withContext(Dispatchers.IO) {
                            val nextRel = relPath(root, File(parent, name))
                            val target = if (WorkspacePathGuard.isSafeSegment(name)) {
                                WorkspacePathGuard.resolveInside(root, nextRel, allowRoot = false)
                            } else null
                            if (target != null && runCatching { f.renameTo(target) }.getOrDefault(false)) nextRel else null
                        }
                    } finally {
                        busy = false
                    }
                    if (renamedPath != null) {
                        onPathChanged(sheet.path, renamedPath)
                        refresh()
                        onDone()
                    } else onToast(resources.getString(R.string.fs_rename_failed, f.name))
                }
            }
        }
        is Sheet.Delete -> {
            val f = file(sheet.path)
            if (f == null) {
                DismissMissing(sheet, onDone)
                return
            }
            val isDir by produceState(false, f) { value = withContext(Dispatchers.IO) { f.isDirectory } }
            var busy by remember(sheet) { mutableStateOf(false) }
            DshSheetTitle(stringResource(R.string.fs_delete_title, f.name))
            Text(
                stringResource(if (isDir) R.string.fs_delete_dir_lead else R.string.fs_delete_lead),
                style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.5.sp, lineHeight = 21.75.sp),
                color = c.t2,
                modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 14.dp),
            )
            val deleted = stringResource(R.string.fs_deleted)
            val deleteFailed = stringResource(R.string.fs_delete_failed, f.name)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DshButton(stringResource(R.string.fs_cancel), onDone, Modifier.weight(1f), kind = DshButtonKind.Ghost, enabled = !busy)
                DshButton(stringResource(R.string.fs_delete), {
                    if (busy) return@DshButton
                    busy = true
                    scope.launch {
                        val ok = try {
                            withContext(Dispatchers.IO) { deleteTree(f, root = root) }
                        } finally {
                            busy = false
                        }
                        if (ok) onPathChanged(sheet.path, null)
                        refresh()
                        onToast(if (ok) deleted else deleteFailed)
                        onDone()
                    }
                }, Modifier.weight(1f), kind = DshButtonKind.Danger, enabled = !busy, icon = DshGlyphs.Trash)
            }
        }
        Sheet.Clone -> {
            var url by remember { mutableStateOf("") }
            var busy by remember { mutableStateOf(false) }
            var error by remember { mutableStateOf<String?>(null) }
            val cloned = stringResource(R.string.fs_cloned)
            val trimmedUrl = url.trim()
            val dirName = cloneDirNameOf(trimmedUrl)
            val urlValid = isValidCloneUrl(trimmedUrl) && dirName != null
            val atRoot = currentDir.isEmpty()
            val canClone = !busy && git != null && atRoot && urlValid
            val submitClone: () -> Unit = {
                if (canClone && dirName != null) {
                    busy = true
                    error = null
                    scope.launch {
                        val r = try {
                            runSuspendCatching {
                                git?.clone(trimmedUrl, dirName) ?: Result.failure(IllegalStateException("Linux"))
                            }.getOrElse { Result.failure(it) }
                        } finally {
                            busy = false
                        }
                        r.onSuccess { onToast(cloned); refresh(); onDone() }
                            .onFailure { error = resources.getString(R.string.fs_clone_failed, it.message?.ifBlank { null } ?: "git clone") }
                    }
                }
            }
            DshSheetTitle(stringResource(R.string.fs_clone_title))
            Field(url, { url = it; error = null }, stringResource(R.string.fs_url_ph), mono = true, onDone = submitClone)
            val feedback = when {
                git == null -> stringResource(R.string.fs_clone_git_unavailable) to c.t2
                !atRoot -> stringResource(R.string.fs_clone_root_only) to c.t2
                error != null -> error!! to c.danger
                trimmedUrl.isNotEmpty() && !urlValid -> stringResource(R.string.fs_clone_url_invalid) to c.danger
                else -> null
            }
            if (feedback != null) {
                Text(
                    feedback.first,
                    style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp, lineHeight = 18.sp),
                    color = feedback.second,
                    modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                )
            }
            DshButton(
                stringResource(if (busy) R.string.fs_cloning else R.string.fs_clone),
                submitClone,
                Modifier.padding(top = 14.dp).fillMaxWidth(),
                enabled = canClone,
                big = true,
            )
        }
    }
}

@Composable
private fun DismissMissing(key: Any, onDone: () -> Unit) {
    LaunchedEffect(key) { onDone() }
}

/** Проверка URL клонирования (`https://`, непустой хост, без логина/пароля и валидное имя папки назначения). */
internal fun isValidCloneUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isEmpty() || trimmed.startsWith("-")) return false
    if (trimmed.any { it.isWhitespace() || it.code < 0x20 }) return false
    val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    val host = uri.host ?: return false
    if (host.isBlank() || uri.userInfo != null) return false
    if (uri.port != -1 && uri.port !in 1..65535) return false
    return cloneDirNameOf(trimmed) != null
}

/** Безопасное односегментное имя папки назначения из `https://` URL репозитория. */
internal fun cloneDirNameOf(url: String): String? {
    val trimmed = url.trim()
    val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
    val rawPath = uri.path?.trimEnd('/') ?: return null
    if (rawPath.isEmpty()) return null
    val dirName = rawPath.substringAfterLast('/').removeSuffix(".git")
    return dirName.takeIf { WorkspacePathGuard.isSafeSegment(it) && !it.startsWith("-") }
}

/** Лист с полем имени: создать файл/папку или переименовать. */
@Composable
private fun NameForm(title: String, initial: String, action: String, dir: File, except: String? = null, busy: Boolean = false, onSubmit: (String) -> Unit) {
    val c = Dsh.colors
    var name by remember { mutableStateOf(initial) }
    val clean = name.trim()
    val bad = clean.isNotEmpty() && !WorkspacePathGuard.isSafeSegment(clean)
    val existingNames by produceState(emptySet<String>(), dir) {
        value = withContext(Dispatchers.IO) { dir.list()?.toSet().orEmpty() }
    }
    val taken = clean.isNotEmpty() && clean != except && clean in existingNames
    val canSubmit = !busy && clean.isNotEmpty() && !bad && !taken && clean != except
    DshSheetTitle(title)
    Field(name, { name = it }, stringResource(R.string.fs_name_ph), mono = true, onDone = { if (canSubmit) onSubmit(clean) })
    if (bad || taken) {
        Text(
            stringResource(if (bad) R.string.fs_name_bad else R.string.fs_name_taken),
            style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp),
            color = c.danger,
            modifier = Modifier.padding(start = 4.dp, top = 8.dp),
        )
    }
    DshButton(action, { if (canSubmit) onSubmit(clean) }, Modifier.padding(top = 14.dp).fillMaxWidth(), enabled = canSubmit, big = true)
}

/** Поле ввода 54 dp, как `.ob-in`. */
@Composable
private fun Field(value: String, onValue: (String) -> Unit, placeholder: String, mono: Boolean = false, onDone: (() -> Unit)? = null) {
    val c = Dsh.colors
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val style = TextStyle(fontFamily = if (mono) DshFonts.mono else DshFonts.body, fontSize = 15.sp, color = c.t1)
    Box(
        Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(16.dp)).background(c.s2).border(1.5.dp, c.accent, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) Text(placeholder, style = style.copy(color = c.t3), maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicTextField(
            value,
            onValue,
            singleLine = true,
            textStyle = style,
            cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
            modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = placeholder },
        )
    }
}
