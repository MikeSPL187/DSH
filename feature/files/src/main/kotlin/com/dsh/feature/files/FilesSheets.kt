package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSheetHint
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSwitch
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
    currentChanges: List<GitChange> = emptyList(),
    onReviewChanges: (() -> Unit)? = null,
    onOpenWorktree: ((WorktreeRow) -> Unit)? = null,
    onAskDiagnostics: ((String) -> Unit)? = null,
    activeEditorPath: String = "",
    editorLineCount: Int = 0,
    rootLabel: String = "",
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val resources = LocalContext.current.resources
    val clipboard = LocalClipboardManager.current
    when (sheet) {
        Sheet.EditDiscard -> EditDiscardSheet(onEditDrop, onEditKeep)
        Sheet.EditConflict -> {
            val diskLines by produceState<Int?>(null, activeEditorPath) {
                value = if (activeEditorPath.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val target = file(activeEditorPath)
                            if (target == null || !target.isFile || target.length() > MAX_EDIT_BYTES) return@runCatching null
                            val size = target.length()
                            if (size == 0L) return@runCatching 0
                            var lines = 0
                            var lastByte = -1
                            target.inputStream().buffered().use { ins ->
                                val buf = ByteArray(8192)
                                while (true) {
                                    val n = ins.read(buf)
                                    if (n <= 0) break
                                    for (i in 0 until n) {
                                        if (buf[i] == '\n'.code.toByte()) lines++
                                    }
                                    lastByte = buf[n - 1].toInt()
                                }
                            }
                            if (lastByte != '\n'.code) lines + 1 else lines
                        }.getOrNull()
                    }
                } else null
            }
            EditConflictSheet(onEditReload, onEditOverwrite, myLineCount = editorLineCount, diskLineCount = diskLines)
        }
        Sheet.EditDiagnostics -> DiagnosticsSheet(
            diagnostics = diagnostics,
            fileName = activeEditorPath,
            onAskDiagnostics = onAskDiagnostics,
            onJump = onJumpDiagnostic,
        )
        Sheet.EditOutline -> OutlineSheet(outlineSymbols, outlineBusy, onJumpOutline)
        is Sheet.EditDefinitions -> DefinitionsSheet(sheet.targets, onJumpDefinition)
        Sheet.BranchesWorktrees -> if (git != null) {
            BranchesAndWorktreesSheet(
                git = git,
                onChanged = refresh,
                onToast = onToast,
                onDismiss = onDone,
                currentChanges = currentChanges,
                onReviewChanges = onReviewChanges,
                onOpenWorktree = onOpenWorktree,
            )
        } else DismissMissing(sheet, onDone)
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
                begin = { gitHub.begin() },
                await = { gitHub.await() },
                errorOf = { gitHub.errorOf(it) },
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
            val askLabel = stringResource(R.string.fs_fa_ask)
            val attachLabel = stringResource(R.string.fs_fa_attach)
            val downloadLabel = stringResource(R.string.fs_fa_download)
            val shareLabel = stringResource(R.string.fs_fa_share)
            val editLabel = stringResource(R.string.fe_edit)
            val copyPathLabel = stringResource(R.string.fs_fa_copy_path)
            val pathCopiedMsg = stringResource(R.string.fs_path_copied)
            val renameLabel = stringResource(R.string.fs_fa_rename)
            val deleteLabel = stringResource(R.string.fs_fa_delete)

            Row(
                Modifier.padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FileTile(f.name, isDir)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(f.name, style = Mono.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, style = Dsh.type.footnote, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            DshFlatRows(topRule = true, bottomRule = true) {
                if (!isDir) {
                    row { DshRow2(title = askLabel, icon = DshGlyphs.Spark, dense = true, onClick = { onDone(); onAsk(f) }) }
                    row { DshRow2(title = attachLabel, icon = DshGlyphs.At, dense = true, onClick = { onDone(); onAttach(f) }) }
                }
                if (!isDir && onDownload != null) {
                    row { DshRow2(title = downloadLabel, icon = DshGlyphs.Down, dense = true, onClick = { onDone(); onDownload(f) }) }
                }
                if (!isDir && onShare != null) {
                    row { DshRow2(title = shareLabel, icon = DshGlyphs.Share, dense = true, onClick = { onDone(); onShare(f) }) }
                }
                if (!isDir && editable(sheet.path)) {
                    row { DshRow2(title = editLabel, icon = DshGlyphs.FilePen, dense = true, onClick = { onEdit(sheet.path) }) }
                }
                row {
                    DshRow2(
                        title = copyPathLabel,
                        icon = DshGlyphs.Copy,
                        dense = true,
                        onClick = {
                            clipboard.setText(AnnotatedString(sheet.path))
                            onToast(pathCopiedMsg)
                            onDone()
                        },
                    )
                }
                row { DshRow2(title = renameLabel, icon = DshGlyphs.Pencil, dense = true, onClick = { onSheet(Sheet.Rename(sheet.path)) }) }
                row { DshRow2(title = deleteLabel, icon = DshGlyphs.Trash, danger = true, dense = true, onClick = { onSheet(Sheet.Delete(sheet.path)) }) }
            }
        }
        Sheet.Add -> {
            val fileLabel = stringResource(R.string.fs_add_file)
            val folderLabel = stringResource(R.string.fs_add_folder)
            val importLabel = stringResource(R.string.fs_add_import)
            val cloneLabel = stringResource(R.string.fs_add_clone)
            DshSheetTitle(stringResource(R.string.fs_add_title))
            DshFlatRows(topRule = true, bottomRule = true) {
                row { DshRow2(title = fileLabel, icon = DshGlyphs.FilePlus, chevron = true, onClick = { onSheet(Sheet.NewItem(folder = false)) }) }
                row { DshRow2(title = folderLabel, icon = DshGlyphs.FolderPlus, chevron = true, onClick = { onSheet(Sheet.NewItem(folder = true)) }) }
                row { DshRow2(title = importLabel, icon = DshGlyphs.Down, chevron = true, onClick = { onDone(); file(currentDir)?.let(onImport) }) }
                row { DshRow2(title = cloneLabel, icon = DshGlyphs.Git, chevron = true, onClick = { onSheet(Sheet.Clone) }) }
            }
            DshSheetHint(stringResource(R.string.fs_add_hint))
        }
        is Sheet.NewItem -> {
            val parentDir = file(currentDir)
            if (parentDir == null) {
                DismissMissing(sheet, onDone)
                return
            }
            var busy by remember(sheet) { mutableStateOf(false) }
            var openAfter by remember(sheet) { mutableStateOf(!sheet.folder) }
            val location = currentDir.ifEmpty { rootLabel.ifEmpty { "/" } }
            NameForm(
                title = stringResource(if (sheet.folder) R.string.fs_new_folder else R.string.fs_new_file),
                initial = "",
                action = stringResource(R.string.fs_create),
                dir = parentDir,
                busy = busy,
                location = location,
                openAfter = if (!sheet.folder) openAfter else null,
                onOpenAfterChange = if (!sheet.folder) ({ openAfter = it }) else null,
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
                        sheet.folder || !openAfter -> { refresh(); onDone() }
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
            NameForm(
                title = stringResource(R.string.fs_rename_title),
                initial = f.name,
                action = stringResource(R.string.fs_rename),
                dir = parent,
                except = f.name,
                busy = busy,
                location = sheet.path,
                onCancel = onDone,
            ) { name ->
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
            DshNote(
                text = stringResource(if (isDir) R.string.fs_delete_dir_lead else R.string.fs_delete_lead),
                kind = DshNoteKind.Danger,
                icon = DshGlyphs.Trash,
                modifier = Modifier.padding(bottom = 16.dp),
            )
            val deleted = stringResource(R.string.fs_deleted)
            val deleteFailed = stringResource(R.string.fs_delete_failed, f.name)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DshButton(stringResource(R.string.fs_cancel), onDone, Modifier.weight(1f), kind = DshButtonKind.Ghost, enabled = !busy)
                DshButton(
                    stringResource(R.string.fs_delete),
                    {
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
                    },
                    Modifier.weight(1f),
                    kind = DshButtonKind.Danger,
                    enabled = !busy,
                    busy = busy,
                    icon = DshGlyphs.Trash,
                )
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
            if (urlValid && dirName != null) {
                Text(
                    "${stringResource(R.string.fs_wt_folder_label)}: $dirName/",
                    style = Mono.copy(fontSize = 12.sp),
                    color = c.muted,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            val feedback = when {
                git == null -> stringResource(R.string.fs_clone_git_unavailable) to DshNoteKind.Neutral
                !atRoot -> stringResource(R.string.fs_clone_root_only) to DshNoteKind.Warn
                error != null -> error!! to DshNoteKind.Danger
                trimmedUrl.isNotEmpty() && !urlValid -> stringResource(R.string.fs_clone_url_invalid) to DshNoteKind.Danger
                else -> null
            }
            if (feedback != null) {
                DshNote(text = feedback.first, kind = feedback.second, modifier = Modifier.padding(top = 10.dp))
            }
            DshButton(
                stringResource(if (busy) R.string.fs_cloning else R.string.fs_clone),
                submitClone,
                Modifier.padding(top = 14.dp).fillMaxWidth(),
                enabled = canClone,
                busy = busy,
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

/** Лист с полем имени (`16-3`, `18-4`, `64-4`): создать файл/папку или переименовать. */
@Composable
private fun NameForm(
    title: String,
    initial: String,
    action: String,
    dir: File,
    except: String? = null,
    busy: Boolean = false,
    location: String? = null,
    openAfter: Boolean? = null,
    onOpenAfterChange: ((Boolean) -> Unit)? = null,
    onCancel: (() -> Unit)? = null,
    onSubmit: (String) -> Unit,
) {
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
    if (!location.isNullOrBlank()) {
        Text(
            "${stringResource(R.string.fs_new_location)}: $location",
            style = Dsh.type.footnote,
            color = c.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(bottom = 10.dp),
        )
    }
    Field(name, { name = it }, stringResource(R.string.fs_name_ph), mono = true, onDone = { if (canSubmit) onSubmit(clean) })
    if (bad || taken) {
        DshNote(
            text = stringResource(if (bad) R.string.fs_name_bad else R.string.fs_name_taken),
            kind = DshNoteKind.Danger,
            modifier = Modifier.padding(top = 10.dp),
        )
    }
    if (openAfter != null && onOpenAfterChange != null) {
        val openAfterLabel = stringResource(R.string.fs_new_open_after)
        Spacer(Modifier.height(10.dp))
        DshRow2(
            title = openAfterLabel,
            dense = true,
            trailing = { DshSwitch(checked = openAfter, onCheckedChange = onOpenAfterChange, contentDescription = openAfterLabel) },
        )
    }
    if (onCancel != null) {
        Row(Modifier.padding(top = 14.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DshButton(stringResource(R.string.fs_cancel), onCancel, Modifier.weight(1f), kind = DshButtonKind.Ghost, enabled = !busy)
            DshButton(action, { if (canSubmit) onSubmit(clean) }, Modifier.weight(1f), enabled = canSubmit, busy = busy)
        }
    } else {
        DshButton(action, { if (canSubmit) onSubmit(clean) }, Modifier.padding(top = 14.dp).fillMaxWidth(), enabled = canSubmit, busy = busy)
    }
}

/** Поле ввода Дизайн-системы 2.0 (`low`, `13dp` радиус). */
@Composable
private fun Field(value: String, onValue: (String) -> Unit, placeholder: String, mono: Boolean = false, onDone: (() -> Unit)? = null) {
    val c = Dsh.colors
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val style = TextStyle(fontFamily = if (mono) DshFonts.mono else DshFonts.body, fontSize = 15.sp, color = c.ink)
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    Box(
        Modifier.fillMaxWidth().height(52.dp).clip(shape).background(c.low).border(1.5.dp, c.accent, shape).padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) Text(placeholder, style = style.copy(color = c.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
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
