package com.dsh

import com.dsh.feature.files.DefinitionTarget
import com.dsh.feature.files.DiagnosticSeverity
import com.dsh.feature.files.EditorDiagnostic
import com.dsh.feature.files.FilesCodeIntel
import com.dsh.feature.files.OutlineSymbol
import com.dsh.runtime.host.WorkspaceCodeIntel

/** Мост экрана «Файлы» к [WorkspaceCodeIntel] (LSP-диагностики, Outline через LSP/`ctags`, Go-to-Definition). */
internal class WorkspaceFilesCodeIntel(
    private val engine: WorkspaceCodeIntel,
) : FilesCodeIntel {

    override fun supportsDiagnostics(relativePath: String): Boolean =
        engine.supportsLsp(relativePath)

    override suspend fun diagnostics(relativePath: String, text: String): List<EditorDiagnostic> =
        engine.diagnostics(relativePath, text).map { d ->
            EditorDiagnostic(
                line = d.line,
                col = d.col,
                endLine = d.endLine,
                endCol = d.endCol,
                severity = when (d.severity) {
                    1 -> DiagnosticSeverity.ERROR
                    2 -> DiagnosticSeverity.WARNING
                    3 -> DiagnosticSeverity.INFO
                    else -> DiagnosticSeverity.HINT
                },
                message = d.message,
                source = d.source,
            )
        }

    override suspend fun outline(relativePath: String, text: String): List<OutlineSymbol> =
        engine.outline(relativePath, text).map(::mapSymbol)

    override suspend fun definition(
        relativePath: String,
        text: String,
        line: Int,
        col: Int,
    ): List<DefinitionTarget> = engine.definition(relativePath, text, line, col).map { loc ->
        DefinitionTarget(
            relativePath = loc.relativePath,
            line = loc.line,
            col = loc.col,
            preview = loc.preview,
        )
    }

    override suspend fun closeDocument(relativePath: String) {
        engine.closeDocument(relativePath)
    }

    private fun mapSymbol(item: WorkspaceCodeIntel.SymbolItem): OutlineSymbol = OutlineSymbol(
        name = item.name,
        kind = item.kind,
        line = item.line,
        col = item.col,
        detail = item.detail,
        children = item.children.map(::mapSymbol),
    )
}
