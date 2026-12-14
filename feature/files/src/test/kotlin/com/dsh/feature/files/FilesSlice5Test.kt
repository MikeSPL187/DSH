package com.dsh.feature.files

import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Регрессионные тесты для исправлений Slice 5 (клон URL, переписывание путей, FindBar current, DiffReview prompt). */
class FilesSlice5Test {

    @Test
    fun cloneUrlAndDirNameValidationMatchesSecurityGuard() {
        assertTrue(isValidCloneUrl("https://github.com/MikeSPL187/DSH.git"))
        assertEquals("DSH", cloneDirNameOf("https://github.com/MikeSPL187/DSH.git"))
        assertEquals("repo", cloneDirNameOf("https://github.com/user/repo/"))

        assertFalse(isValidCloneUrl("git@github.com:MikeSPL187/DSH.git"))
        assertFalse(isValidCloneUrl("https://"))
        assertFalse(isValidCloneUrl("https://github.com/"))
        assertFalse(isValidCloneUrl("http://github.com/user/repo.git"))
        assertFalse(isValidCloneUrl("https://user:pass@github.com/user/repo.git"))
        assertFalse(isValidCloneUrl("https://github.com/user/-evil.git"))
        assertFalse(isValidCloneUrl("https://github.com/user/.."))
        assertNull(cloneDirNameOf("https://github.com/user/-evil.git"))
    }

    @Test
    fun rewritePathOnChangeUpdatesAndDropsExactAndChildPathsOnly() {
        assertEquals("lib", rewritePathOnChange("src", "src", "lib"))
        assertEquals("lib/ui/App.kt", rewritePathOnChange("src/ui/App.kt", "src", "lib"))
        assertEquals("src2/App.kt", rewritePathOnChange("src2/App.kt", "src", "lib"))
        assertNull(rewritePathOnChange("src", "src", null))
        assertNull(rewritePathOnChange("src/ui/App.kt", "src", null))
        assertEquals("src2/App.kt", rewritePathOnChange("src2/App.kt", "src", null))
    }

    @Test
    fun editorNormalizesCurrentIndexAfterUndoAndShrinkingMatches() {
        val editor = FileEditor()
        editor.change(TextFieldValue("alpha beta alpha gamma alpha"), now = 1)
        editor.findOpen = true
        editor.query = "alpha"
        editor.replacement = "omega"
        editor.seek(0)
        assertEquals(0, editor.current)
        assertEquals(3, editor.replaceEverything())
        assertEquals(-1, editor.current)

        editor.undo()
        assertEquals(3, editor.matches.size)
        assertEquals(0, editor.normalizeCurrent())

        editor.current = 2
        editor.change(TextFieldValue("alpha only"), now = 5_000)
        assertEquals(1, editor.matches.size)
        assertEquals(0, editor.normalizeCurrent())
        editor.seek(1)
        assertEquals(0, editor.current)
    }

    @Test
    fun formatDiffReviewCommentsPromptRespectsLocalizedHeader() {
        val header = "Пожалуйста, учти эти замечания по ревью изменений:"
        val prompt = formatDiffReviewCommentsPrompt(
            listOf(DiffLineComment("src/Main.kt", 12, "val a = 1", "Переименуй")),
            header = header,
        )
        assertTrue(prompt.startsWith("$header\n1. `src/Main.kt:12`"))
    }
}
