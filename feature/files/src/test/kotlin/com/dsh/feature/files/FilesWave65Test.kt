package com.dsh.feature.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Регрессионные тесты блока 6.5.4 (DSH-022, DSH-023, DSH-104, DSH-115). */
class FilesWave65Test {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun sameSizeSameMtimeExternalEditTriggersConflict() {
        val f = tmp.newFile("a.txt").apply { writeText("aaaa"); setLastModified(1_600_000_000_000L) }
        val doc = openForEdit(f, tmp.root).getOrThrow()

        // DSH-022: равноразмерная внешняя правка с восстановлением того же mtime должна дать Conflict
        f.writeText("bbbb")
        f.setLastModified(doc.stamp.second)
        assertEquals(SaveResult.Conflict, saveEdit(f, "mine", false, doc.stamp, root = tmp.root).getOrThrow())
    }

    @Test
    fun mixedLineEndingsArePreservedOnSave() {
        val f = tmp.newFile("mix.txt").apply { writeBytes("line1\r\nline2\nline3\n".toByteArray()) }
        val doc = openForEdit(f, tmp.root).getOrThrow()
        val edited = doc.text.replace("line2", "LINE2")
        val saved = saveEdit(f, edited, doc.crlf, doc.stamp, root = tmp.root, originalRaw = doc.originalRaw).getOrThrow()
        assertTrue(saved is SaveResult.Saved)
        // DSH-023: строка 1 осталась CRLF, строки 2 и 3 остались LF
        assertEquals("line1\r\nLINE2\nline3\n", f.readText())

        // Вставка новой строки в начало смешанного файла не сдвигает окончания нетронутого суффикса
        val doc2 = openForEdit(f, tmp.root).getOrThrow()
        val inserted = "added\n" + doc2.text
        val saved2 = saveEdit(f, inserted, doc2.crlf, doc2.stamp, root = tmp.root, originalRaw = doc2.originalRaw).getOrThrow() as SaveResult.Saved
        assertEquals(f.readText(), saved2.savedRaw)
        assertTrue(f.readText().endsWith("line1\r\nLINE2\nline3\n"))
    }

    @Test
    fun editorBlocksAllMutationsWhileSaving() {
        val editor = FileEditor()
        editor.change(androidx.compose.ui.text.input.TextFieldValue("hello world"), now = 1)
        editor.query = "world"
        editor.replacement = "earth"
        editor.saving = true
        editor.insert("!")
        editor.replaceCurrent()
        assertEquals(0, editor.replaceEverything())
        editor.undo()
        editor.redo()
        assertEquals("hello world", editor.value.text)
    }

    @Test
    fun saveEditRejectsContentExceedingMaxEditBytes() {
        val f = tmp.newFile("big.txt").apply { writeText("ok") }
        val doc = openForEdit(f, tmp.root).getOrThrow()
        val oversized = "x".repeat((MAX_EDIT_BYTES + 10).toInt())
        val res = saveEdit(f, oversized, false, doc.stamp, root = tmp.root)
        // DSH-104: редактор не должен сохранять файл, который сам не откроет
        assertEquals(EditProblem.TOO_BIG, (res.exceptionOrNull() as? EditException)?.problem)
        assertEquals("ok", f.readText())
    }

    @Test
    fun walkFilesTrackedReportsCappedFlag() {
        val dir = tmp.newFolder("many")
        repeat(5) { File(dir, "f$it.txt").writeText("hi") }
        val uncapped = walkFilesTracked(dir, limit = 10)
        assertFalse(uncapped.capped)
        assertEquals(5, uncapped.files.size)

        val capped = walkFilesTracked(dir, limit = 3)
        assertTrue("DSH-115: truncation must be surfaced via capped=true", capped.capped)
        assertEquals(3, capped.files.size)
    }
}
