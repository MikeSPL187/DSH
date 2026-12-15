package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCodeBlock
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.DshTextInput

/** Лист «Выйти без сохранения?» (`18-1`): «Сохранить» / «Не сохранять». */
@Composable
internal fun ColumnScope.EditDiscardSheet(onDrop: () -> Unit, onKeep: () -> Unit) {
    DshSheetTitle(stringResource(R.string.fe_discard_title))
    Text(
        stringResource(R.string.fe_discard_hint),
        style = Dsh.type.callout,
        color = Dsh.colors.soft,
        modifier = Modifier.padding(bottom = 16.dp),
    )
    SheetActionButtons(
        secondaryLabel = stringResource(R.string.fe_drop),
        onSecondary = onDrop,
        primaryLabel = stringResource(R.string.fe_save),
        onPrimary = onKeep,
    )
}

/** Лист «Файл изменился» (`18-2`): сравнение версий + «Открыть новый» / «Перезаписать». */
@Composable
internal fun ColumnScope.EditConflictSheet(
    onReload: () -> Unit,
    onOverwrite: () -> Unit,
    myLineCount: Int = 0,
    diskLineCount: Int? = null,
) {
    val c = Dsh.colors
    val mineTitle = stringResource(R.string.fe_conflict_mine)
    val diskTitle = stringResource(R.string.fe_conflict_disk)
    val mineLines = if (myLineCount > 0) stringResource(R.string.fe_conflict_lines, myLineCount) else null
    val diskLines = diskLineCount?.takeIf { it >= 0 }?.let { stringResource(R.string.fe_conflict_lines, it) }

    DshSheetTitle(stringResource(R.string.fe_conflict_title))
    Text(
        stringResource(R.string.fe_conflict_hint),
        style = Dsh.type.callout,
        color = c.soft,
        modifier = Modifier.padding(bottom = 14.dp),
    )
    if (mineLines != null || diskLines != null) {
        DshFlatRows(topRule = true, bottomRule = true, modifier = Modifier.padding(bottom = 16.dp)) {
            if (mineLines != null) {
                row {
                    DshRow2(
                        title = mineTitle,
                        icon = DshGlyphs.Pencil,
                        iconTint = c.accent,
                        trailingText = mineLines,
                        dense = true,
                    )
                }
            }
            if (diskLines != null) {
                row {
                    DshRow2(
                        title = diskTitle,
                        icon = DshGlyphs.FileText,
                        iconTint = c.warn,
                        trailingText = diskLines,
                        dense = true,
                    )
                }
            }
        }
    }
    SheetActionButtons(
        secondaryLabel = stringResource(R.string.fe_reload),
        onSecondary = onReload,
        primaryLabel = stringResource(R.string.fe_overwrite),
        onPrimary = onOverwrite,
    )
}

@Composable
private fun SheetActionButtons(
    secondaryLabel: String,
    onSecondary: () -> Unit,
    primaryLabel: String,
    onPrimary: () -> Unit,
) {
    if (LocalDensity.current.fontScale >= 1.2f) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DshButton(primaryLabel, onPrimary, Modifier.fillMaxWidth(), kind = DshButtonKind.Primary)
            DshButton(secondaryLabel, onSecondary, Modifier.fillMaxWidth(), kind = DshButtonKind.Ghost)
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DshButton(secondaryLabel, onSecondary, Modifier.weight(1f), kind = DshButtonKind.Ghost)
            DshButton(primaryLabel, onPrimary, Modifier.weight(1f), kind = DshButtonKind.Primary)
        }
    }
}

/** Лист диагностик LSP (`17-4`): вкладки Все/Ошибки/Замечания, плоский список и «Обсудить с агентом». */
@Composable
fun ColumnScope.DiagnosticsSheet(
    diagnostics: List<EditorDiagnostic>,
    fileName: String = "",
    onAskDiagnostics: ((String) -> Unit)? = null,
    onJump: (EditorDiagnostic) -> Unit,
) {
    val c = Dsh.colors
    var filterTab by remember(diagnostics) { mutableIntStateOf(0) }
    val errCount = remember(diagnostics) { diagnostics.count { it.severity == DiagnosticSeverity.ERROR } }
    val warnCount = remember(diagnostics) { diagnostics.count { it.severity == DiagnosticSeverity.WARNING } }
    val filtered = remember(diagnostics, filterTab) {
        when (filterTab) {
            1 -> diagnostics.filter { it.severity == DiagnosticSeverity.ERROR }
            2 -> diagnostics.filter { it.severity == DiagnosticSeverity.WARNING }
            else -> diagnostics
        }
    }

    DshSheetTitle(stringResource(R.string.fe_diag_title))
    if (diagnostics.isEmpty()) {
        Text(
            stringResource(R.string.fe_diag_none),
            style = Dsh.type.body,
            color = c.muted,
            modifier = Modifier.padding(vertical = 14.dp),
        )
        return
    }
    DshTabs(
        tabs = listOf(
            stringResource(R.string.fe_diag_all, diagnostics.size),
            stringResource(R.string.fe_diag_errors, errCount),
            stringResource(R.string.fe_diag_warnings, warnCount),
        ),
        selectedIndex = filterTab,
        onSelect = { filterTab = it },
        scrollable = false,
        modifier = Modifier.padding(bottom = 10.dp),
    )

    val errLabel = stringResource(R.string.fe_diag_err)
    val warnLabel = stringResource(R.string.fe_diag_warn)
    val infoLabel = stringResource(R.string.fe_diag_info)

    DshFlatRows(topRule = false, bottomRule = true) {
        filtered.forEach { d ->
            val sevText = when (d.severity) {
                DiagnosticSeverity.ERROR -> errLabel
                DiagnosticSeverity.WARNING -> warnLabel
                DiagnosticSeverity.INFO, DiagnosticSeverity.HINT -> infoLabel
            }
            val meta = listOfNotNull(sevText, d.source.takeIf { it.isNotBlank() }).joinToString(" · ")
            row {
                val ink = when (d.severity) {
                    DiagnosticSeverity.ERROR -> c.danger
                    DiagnosticSeverity.WARNING -> c.warn
                    DiagnosticSeverity.INFO, DiagnosticSeverity.HINT -> c.accent
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clickable(role = Role.Button) { onJump(d) }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(Modifier.padding(top = 6.dp).size(8.dp).clip(CircleShape).background(ink))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${d.line}:${d.col}", style = Mono.copy(fontWeight = FontWeight.Medium, fontSize = 12.sp), color = ink)
                            Text(meta, style = Dsh.type.caption, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(d.message, style = Dsh.type.callout, color = c.ink)
                    }
                }
            }
        }
    }

    if (onAskDiagnostics != null) {
        val summary = remember(filtered) {
            filtered.take(12).joinToString("\n") { "- ${it.line}:${it.col} [${it.severity.name}] ${it.message}" }
        }
        val prompt = stringResource(R.string.fe_diag_ask_prompt, fileName.ifBlank { "file" }, summary)
        Spacer(Modifier.height(14.dp))
        DshButton(
            text = stringResource(R.string.fe_diag_ask),
            onClick = { onAskDiagnostics(prompt) },
            kind = DshButtonKind.Primary,
            icon = DshGlyphs.Spark,
            enabled = filtered.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Spacer(Modifier.height(6.dp))
}

/** Лист структуры файла (`17-2`): фильтр символов + плоские строки + номер строки справа. */
@Composable
fun ColumnScope.OutlineSheet(
    symbols: List<OutlineSymbol>,
    loading: Boolean,
    onJump: (OutlineSymbol) -> Unit,
) {
    val c = Dsh.colors
    var filter by remember(symbols) { mutableStateOf("") }
    DshSheetTitle(stringResource(R.string.fe_outline))
    if (loading) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DshSpinner(color = c.accent, size = 18.dp, stroke = 2.dp)
            Text(stringResource(R.string.fe_outline_loading), style = Dsh.type.body, color = c.soft)
        }
        return
    }
    val flat = remember(symbols) { flattenOutline(symbols) }
    if (flat.isEmpty()) {
        Text(
            stringResource(R.string.fe_outline_empty),
            style = Dsh.type.body,
            color = c.muted,
            modifier = Modifier.padding(vertical = 14.dp),
        )
        return
    }
    DshTextInput(
        value = filter,
        onValueChange = { filter = it },
        placeholder = stringResource(R.string.fe_outline_filter),
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
    )
    val q = filter.trim()
    val shown = remember(flat, q) {
        if (q.isEmpty()) flat else flat.filter { (_, sym) ->
            sym.name.contains(q, ignoreCase = true) ||
                sym.detail.contains(q, ignoreCase = true) ||
                sym.kind.contains(q, ignoreCase = true)
        }
    }
    DshFlatRows(topRule = true, bottomRule = true) {
        shown.forEach { (depth, sym) ->
            row {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button) { onJump(sym) }
                        .padding(start = (depth * 12).dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        sym.kind.take(4).uppercase(),
                        style = Mono.copy(fontWeight = FontWeight.SemiBold, fontSize = 10.5.sp),
                        color = c.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(c.blueSoft)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(sym.name, style = Mono.copy(fontWeight = FontWeight.Medium, fontSize = 13.5.sp), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (sym.detail.isNotBlank()) {
                            Text(sym.detail, style = Dsh.type.caption, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Text(":${sym.line}", style = Mono.copy(fontSize = 12.sp), color = c.muted)
                }
            }
        }
    }
    Spacer(Modifier.height(6.dp))
}

/** Лист выбора цели «Перейти к определению» (`17-3`): плоские строки + тёмное превью кода. */
@Composable
fun ColumnScope.DefinitionsSheet(
    targets: List<DefinitionTarget>,
    onJump: (DefinitionTarget) -> Unit,
) {
    val c = Dsh.colors
    val openLabel = stringResource(R.string.fe_def_open)
    DshSheetTitle(stringResource(R.string.fe_def_title))
    DshFlatRows(topRule = true, bottomRule = true) {
        targets.forEach { target ->
            val ext = target.relativePath.substringAfterLast('.', "").lowercase()
            row {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { onJump(target) }
                        .padding(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "${target.relativePath}:${target.line}:${target.col}",
                            style = Mono.copy(fontWeight = FontWeight.Medium, fontSize = 13.sp),
                            color = c.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        DshTag(text = openLabel, bg = c.blueSoft, ink = c.accent)
                    }
                    if (target.preview.isNotBlank()) {
                        DshCodeBlock(code = target.preview, language = ext)
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(6.dp))
}
