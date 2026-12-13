package com.dsh.runtime.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Регрессионные тесты блока 6.5.3 (DSH-014..020, DSH-098..101, DSH-180, DSH-182, DSH-183). */
class FileCheckpointsWave65Test {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun hashCollisionAndSameSecondPointsAreDisambiguated() {
        val proj = tmp.newFolder("p1").apply { File(this, "a.txt").writeText("v1") }
        val store = tmp.newFolder("s1")
        val cp = FileCheckpoints(proj, store)

        // DSH-018: две точки в одной секунде получают разные commit id и уникальные ссылки
        val p1 = cp.snapshot("sess", "Aa", now = 1_700_000_000_000L, requestId = "req-1")!!
        val p2 = cp.snapshot("sess", "BB", now = 1_700_000_000_000L, requestId = "req-2")!!
        assertNotEquals(p1.id, p2.id)
        assertNotEquals(p1.refKey(), p2.refKey())

        // DSH-098: коллизия 32-битного hashCode ("Aa".hashCode() == "BB".hashCode()) не подменяет точку
        assertEquals(p1.id, cp.pointFor("sess", "Aa", sentAt = 1_700_000_000_100L)?.id)
        assertEquals(p2.id, cp.pointFor("sess", "BB", sentAt = 1_700_000_000_100L)?.id)
        assertEquals(p1.id, cp.pointFor("sess", "ignored", sentAt = 0L, requestId = "req-1")?.id)
    }

    @Test
    fun corruptPointsAndVariantsAreBackedUpAndNotOverwritten() {
        val proj = tmp.newFolder("p2").apply { File(this, "a.txt").writeText("v1") }
        val store = tmp.newFolder("s2")
        val cp = FileCheckpoints(proj, store)
        val storageDir = FileCheckpoints.storageDirFor(proj, store).apply { mkdirs() }

        // DSH-099: битый points.json не перезаписывается одной записью
        File(storageDir, "points.json").writeText("{corrupt")
        assertNull(cp.snapshot("sess", "hello"))
        assertTrue(storageDir.listFiles().orEmpty().any { it.name.startsWith("points.json.corrupt-") })

        // DSH-180: битый variants.json не перезаписывается при putGroup
        File(storageDir, "variants.json").writeText("{corrupt")
        val failedPut = runCatching {
            cp.putGroup(FileCheckpoints.Group("id", 1, listOf(FileCheckpoints.Variant("s1"))))
        }.isFailure
        assertTrue(failedPut)
        assertTrue(storageDir.listFiles().orEmpty().any { it.name.startsWith("variants.json.corrupt-") })
    }

    @Test
    fun attachmentsDirIsProtectedAndMoveStoragePreservesHistory() {
        val proj = tmp.newFolder("p3")
        val store = tmp.newFolder("s3")
        File(proj, "code.kt").writeText("v1")
        val cp = FileCheckpoints(proj, store)
        val p1 = cp.snapshot("sess", "m1")!!

        // DSH-183: папка attachments не удаляется при откате
        val att = File(proj, "attachments/pic.png").apply { parentFile!!.mkdirs(); writeText("png") }
        File(proj, "code.kt").writeText("v2")
        assertTrue(cp.restore(p1, "sess").isSuccess)
        assertEquals("v1", File(proj, "code.kt").readText())
        assertTrue("attachments must survive restore", att.isFile)

        // DSH-182: изменение diff относительно предпросмотра прерывает restore
        val preview = cp.preview(p1)!!
        File(proj, "extra.txt").writeText("appeared later")
        val mismatch = cp.restore(p1, "sess", expectedPreview = preview)
        assertTrue(mismatch.exceptionOrNull() is FileCheckpoints.PreviewChangedException)
        assertTrue("file created after preview must not be deleted", File(proj, "extra.txt").isFile)

        // DSH-020: перенос хранилища при переименовании проекта
        val renamed = File(proj.parentFile, "p3-renamed")
        assertTrue(proj.renameTo(renamed))
        assertTrue(FileCheckpoints.moveStorage(proj, renamed, store))
        val cpRenamed = FileCheckpoints(renamed, store)
        assertNotNull(cpRenamed.pointById(p1.id))
    }

    @Test
    fun restoreDetectsSameMtimeRewriteAndPreservesIgnoredFiles() {
        val proj = tmp.newFolder("p4")
        val store = tmp.newFolder("s4")
        val f = File(proj, "data.txt").apply { writeText("aaaa"); setLastModified(1_600_000_000_000L) }
        val cp = FileCheckpoints(proj, store)
        val p1 = cp.snapshot("sess", "m1")!!

        // DSH-019: равноразмерная правка с возвратом прежнего mtime должна попасть в новый снимок
        f.writeText("bbbb")
        f.setLastModified(1_600_000_000_000L)
        val p2 = cp.snapshot("sess", "m2")!!
        val diff = cp.changes(p1, p2)!!
        assertEquals(listOf("data.txt"), diff.modified)

        // DSH-014: файлы, защищённые .gitignore (даже <= 5 MiB) и файлы > 5 MiB переживают restore -> undo
        File(proj, ".gitignore").writeText("secret.env\n")
        val secret = File(proj, "secret.env").apply { writeText("TOKEN=1") }
        val big = File(proj, "huge.bin").apply { writeBytes(ByteArray((FileCheckpoints.MAX_FILE_BYTES + 16).toInt())) }
        val (_, undoPoint) = cp.restore(p1, "sess").getOrThrow()
        assertTrue("ignored secret must survive restore", secret.isFile)
        assertTrue("large >5MiB file must survive restore", big.isFile)
        assertTrue(cp.restore(undoPoint, "sess").isSuccess)
        assertTrue("ignored secret must survive undo even when .gitignore was temporarily removed", secret.isFile)
        assertEquals("TOKEN=1", secret.readText())
        assertTrue("large >5MiB file must survive undo", big.isFile)
    }

    @Test
    fun restoreRejectsTypeConflictsBeforeMutatingFiles() {
        val proj = tmp.newFolder("p5")
        val store = tmp.newFolder("s5")
        File(proj, "a.txt").writeText("v1")
        File(proj, "z/child.txt").apply { parentFile!!.mkdirs(); writeText("child") }
        val cp = FileCheckpoints(proj, store)
        val p1 = cp.snapshot("sess", "m1")!!

        // Заменяем каталог z на файл z и создаём неотслеживаемый конфликт через .gitignore
        File(proj, "z").deleteRecursively()
        File(proj, ".gitignore").writeText("z\n")
        File(proj, "z").writeText("blocking-file")
        File(proj, "a.txt").writeText("v2")

        val pointsBefore = cp.points().size
        val res = cp.restore(p1, "sess")
        assertTrue("z -> z/child type conflict must fail restore", res.isFailure)
        assertEquals("v2", File(proj, "a.txt").readText())
        assertEquals("blocking-file", File(proj, "z").readText())
        assertEquals("failed conflict check must not persist UNDO_TEXT point", pointsBefore, cp.points().size)
    }

    @Test
    fun pointForDoesNotCrossMatchDifferentRequestIdOnMissingSnapshot() {
        val proj = tmp.newFolder("p6").apply { File(this, "a.txt").writeText("v1") }
        val store = tmp.newFolder("s6")
        val cp = FileCheckpoints(proj, store)
        val p1 = cp.snapshot("sess", "same prompt", now = 1_700_000_000_000L, requestId = "req-1")!!
        assertEquals(p1.id, cp.pointFor("sess", "same prompt", sentAt = 1_700_000_000_500L, requestId = "req-1")?.id)
        // Повторный промпт req-2 без собственного снимка не должен ошибочно забирать снимок req-1 (DSH-098)
        assertNull(cp.pointFor("sess", "same prompt", sentAt = 1_700_000_001_000L, requestId = "req-2"))
    }

    @Test
    fun restoreAndUndoPreservesFilesInsideGitignoredDirectory() {
        val proj = tmp.newFolder("p7")
        val store = tmp.newFolder("s7")
        File(proj, "main.kt").writeText("v1")
        val cp = FileCheckpoints(proj, store)
        val p1 = cp.snapshot("sess", "m1")!!

        // DSH-014: файлы внутри игнорируемого каталога `secrets/` (даже <= 5 MiB) переживают restore -> undo.
        File(proj, ".gitignore").writeText("secrets/\n")
        val token = File(proj, "secrets/token.txt").apply { parentFile!!.mkdirs(); writeText("TOP_SECRET") }
        val nested = File(proj, "secrets/sub/key.pem").apply { parentFile!!.mkdirs(); writeText("PRIVATE_KEY") }
        File(proj, "main.kt").writeText("v2")

        val (_, undoPoint) = cp.restore(p1, "sess").getOrThrow()
        assertEquals("v1", File(proj, "main.kt").readText())
        assertTrue("file inside ignored directory must survive restore", token.isFile)
        assertTrue("nested file inside ignored directory must survive restore", nested.isFile)

        assertTrue(cp.restore(undoPoint, "sess").isSuccess)
        assertEquals("v2", File(proj, "main.kt").readText())
        assertTrue("file inside ignored directory must survive undo", token.isFile)
        assertEquals("TOP_SECRET", token.readText())
        assertTrue("nested file inside ignored directory must survive undo", nested.isFile)
        assertEquals("PRIVATE_KEY", nested.readText())
    }
}
