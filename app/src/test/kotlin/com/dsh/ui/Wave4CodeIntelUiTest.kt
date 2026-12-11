package com.dsh.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.DshTheme
import com.dsh.feature.files.DefinitionTarget
import com.dsh.feature.files.DefinitionsSheet
import com.dsh.feature.files.DiagnosticSeverity
import com.dsh.feature.files.DiagnosticsBadge
import com.dsh.feature.files.DiagnosticsSheet
import com.dsh.feature.files.EditorDiagnostic
import com.dsh.feature.files.OutlineSheet
import com.dsh.feature.files.OutlineSymbol
import com.dsh.feature.settings.ui.LspRow
import com.dsh.feature.settings.ui.LspUi
import com.dsh.feature.settings.ui.SettingsHomeScreen
import com.dsh.feature.settings.ui.SettingsUi
import com.dsh.feature.settings.ui.StPage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** UI-регрессия Wave 4.4: менеджер LSP, бейдж и лист диагностик, Outline и Go-to-Definition. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru-w360dp-h740dp-xxhdpi")
class Wave4CodeIntelUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun lspSettingsPageAndSheetRenderAt360dpFontScale13InGraphite() {
        val ui = SettingsUi(
            lsp = LspUi(
                restartNeeded = true,
                servers = listOf(
                    LspRow(
                        id = "typescript",
                        name = "TypeScript / JavaScript",
                        command = "typescript-language-server",
                        args = listOf("--stdio"),
                        extensions = listOf(".ts", ".tsx", ".js"),
                        enabled = true,
                        installed = true,
                        builtin = true,
                    ),
                    LspRow(
                        id = "rust",
                        name = "Rust",
                        command = "rust-analyzer",
                        extensions = listOf(".rs"),
                        enabled = true,
                        installed = false,
                        builtin = true,
                    ),
                ),
            ),
        )
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 1.3f)) {
                DshTheme(darkTheme = true) {
                    Box(Modifier.requiredSize(360.dp, 740.dp)) {
                        SettingsHomeScreen(ui = ui, onClose = {}, initialPage = StPage.Lsp)
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("TypeScript / JavaScript")).assertExists()
        compose.onNode(hasText("Rust")).assertExists()
    }

    @Test
    fun lspAddPageRendersInPorcelainTheme() {
        compose.setContent {
            DshTheme(darkTheme = false) {
                Box(Modifier.requiredSize(412.dp, 915.dp)) {
                    SettingsHomeScreen(ui = SettingsUi(), onClose = {}, initialPage = StPage.LspAdd)
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("ID сервера")).assertExists()
        compose.onNode(hasText("Language ID в LSP")).assertExists()
    }

    @Test
    fun diagnosticsBadgeAndSheetsMeetTouchTargetAndJumpOnTap() {
        val diags = listOf(
            EditorDiagnostic(line = 12, col = 5, severity = DiagnosticSeverity.ERROR, message = "Unresolved reference: foo", source = "kotlin"),
            EditorDiagnostic(line = 18, col = 3, severity = DiagnosticSeverity.WARNING, message = "Unused variable", source = "kotlin"),
        )
        val symbols = listOf(
            OutlineSymbol("AppService", "class", line = 3, col = 1),
            OutlineSymbol("start", "function", line = 14, col = 5, detail = "AppService"),
        )
        var jumpedDiagLine = -1
        var jumpedSymLine = -1
        var openedDiag = false
        compose.setContent {
            DshTheme(darkTheme = true) {
                Column(Modifier.requiredSize(360.dp, 740.dp)) {
                    DiagnosticsBadge(diags) { openedDiag = true }
                    DiagnosticsSheet(diags) { jumpedDiagLine = it.line }
                    OutlineSheet(symbols, loading = false) { jumpedSymLine = it.line }
                    DefinitionsSheet(
                        listOf(DefinitionTarget("src/App.kt", 42, 7, "fun target() {}")),
                    ) {}
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText("1 ош. · 1 пред.")).assertHeightIsAtLeast(40.dp).performClick()
        compose.onNode(hasText("Unresolved reference: foo")).performClick()
        compose.onNode(hasText("AppService") and hasText(":3")).performClick()
        compose.waitForIdle()
        assertEquals(true, openedDiag)
        assertEquals(12, jumpedDiagLine)
        assertEquals(3, jumpedSymLine)
    }
}
