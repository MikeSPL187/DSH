package com.dsh.feature.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class MergeConflictModelTest {

    @Test
    fun parsesAndResolvesTwoWayConflictWithAllStrategies() {
        val raw = listOf(
            "package demo",
            "<<<<<<< HEAD",
            "val mode = \"local\"",
            "=======",
            "val mode = \"incoming\"",
            ">>>>>>> origin/main",
            "fun run() = mode",
            "",
        ).joinToString("\n")

        assertTrue(hasConflictMarkers(raw))
        val parsed = parseMergeConflicts(raw)
        assertFalse(parsed.malformed)
        assertFalse(parsed.crlf)
        assertTrue(parsed.trailingNewline)
        assertEquals(1, parsed.hunks.size)

        val hunk = parsed.hunks.single()
        assertEquals("HEAD", hunk.currentLabel)
        assertEquals("origin/main", hunk.incomingLabel)
        assertEquals(listOf("val mode = \"local\""), hunk.currentLines)
        assertEquals(listOf("val mode = \"incoming\""), hunk.incomingLines)

        val cur = applyConflictResolutions(parsed, mapOf(hunk.id to ConflictChoice.CURRENT))
        assertEquals("package demo\nval mode = \"local\"\nfun run() = mode\n", cur)
        assertFalse(hasConflictMarkers(cur))

        val inc = applyConflictResolutions(parsed, mapOf(hunk.id to ConflictChoice.INCOMING))
        assertEquals("package demo\nval mode = \"incoming\"\nfun run() = mode\n", inc)

        val bothCur = applyConflictResolutions(parsed, mapOf(hunk.id to ConflictChoice.BOTH_CURRENT_FIRST))
        assertEquals("package demo\nval mode = \"local\"\nval mode = \"incoming\"\nfun run() = mode\n", bothCur)

        val bothInc = applyConflictResolutions(parsed, mapOf(hunk.id to ConflictChoice.BOTH_INCOMING_FIRST))
        assertEquals("package demo\nval mode = \"incoming\"\nval mode = \"local\"\nfun run() = mode\n", bothInc)

        val manual = applyConflictResolutions(
            parsed,
            mapOf(hunk.id to ConflictChoice.MANUAL),
            mapOf(hunk.id to "val mode = \"merged\""),
        )
        assertEquals("package demo\nval mode = \"merged\"\nfun run() = mode\n", manual)
    }

    @Test
    fun parsesDiff3BaseSectionWithoutContaminatingCurrentLines() {
        val raw = listOf(
            "<<<<<<< ours",
            "val x = 2",
            "||||||| base",
            "val x = 1",
            "=======",
            "val x = 3",
            ">>>>>>> theirs",
        ).joinToString("\n")

        val parsed = parseMergeConflicts(raw)
        assertFalse(parsed.malformed)
        assertFalse(parsed.trailingNewline)
        val hunk = parsed.hunks.single()
        assertEquals("ours", hunk.currentLabel)
        assertEquals("base", hunk.baseLabel)
        assertEquals("theirs", hunk.incomingLabel)
        assertEquals(listOf("val x = 2"), hunk.currentLines)
        assertEquals(listOf("val x = 1"), hunk.baseLines)
        assertEquals(listOf("val x = 3"), hunk.incomingLines)
        assertEquals("val x = 2", applyConflictResolutions(parsed, mapOf(hunk.id to ConflictChoice.CURRENT)))
    }

    @Test
    fun resolvesMultipleHunksAndEmptySides() {
        val raw = listOf(
            "top",
            "<<<<<<< HEAD",
            "=======",
            "added-from-incoming",
            ">>>>>>> feat",
            "mid",
            "<<<<<<< HEAD",
            "kept-in-head",
            "=======",
            ">>>>>>> feat",
            "bottom",
            "",
        ).joinToString("\n")

        val parsed = parseMergeConflicts(raw)
        assertFalse(parsed.malformed)
        assertEquals(2, parsed.hunks.size)
        val resolved = applyConflictResolutions(
            parsed,
            mapOf(
                parsed.hunks[0].id to ConflictChoice.INCOMING,
                parsed.hunks[1].id to ConflictChoice.INCOMING,
            ),
        )
        assertEquals("top\nadded-from-incoming\nmid\nbottom\n", resolved)
    }

    @Test
    fun malformedAndUnclosedMarkersPreserveAllUserLines() {
        val unclosed = "header\n<<<<<<< HEAD\nline1\n=======\nline2\n"
        val parsed = parseMergeConflicts(unclosed)
        assertTrue(parsed.malformed)
        assertEquals(0, parsed.hunks.size)
        assertEquals(unclosed, applyConflictResolutions(parsed, emptyMap()))

        val nested = "<<<<<<< HEAD\n<<<<<<< inner\nfoo\n=======\nbar\n>>>>>>> end\n"
        val parsedNested = parseMergeConflicts(nested)
        assertTrue(parsedNested.malformed)
        assertEquals(nested, applyConflictResolutions(parsedNested, emptyMap()))
    }

    @Test
    fun preservesCrlfAndRoundTripsThroughAtomicSaveEdit() {
        val dir = createTempDirectory("dsh_mc_test").toFile()
        try {
            val file = File(dir, "App.kt")
            val raw = "val a = 1\r\n<<<<<<< HEAD\r\nval b = 2\r\n=======\r\nval b = 3\r\n>>>>>>> main\r\n"
            file.writeBytes(raw.toByteArray(Charsets.UTF_8))

            val doc = openForEdit(file, dir).getOrThrow()
            assertTrue(doc.crlf)
            val parsed = parseMergeConflicts(doc.text)
            assertFalse(parsed.malformed)
            val resolved = applyConflictResolutions(parsed, mapOf(parsed.hunks.single().id to ConflictChoice.INCOMING))
            assertFalse(hasConflictMarkers(resolved))

            val saved = saveEdit(file, resolved, doc.crlf, doc.stamp, root = dir, originalRaw = doc.originalRaw).getOrThrow()
            assertTrue(saved is SaveResult.Saved)
            assertEquals("val a = 1\r\nval b = 3\r\n", file.readBytes().toString(Charsets.UTF_8))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun loneDiff3BaseMarkerIsDetectedAsConflictAndMalformed() {
        val strayBase = "val a = 1\n||||||| base\nval b = 2\n"
        assertTrue(hasConflictMarkers(strayBase))
        val parsed = parseMergeConflicts(strayBase)
        assertTrue(parsed.malformed)
        assertEquals(0, parsed.hunks.size)
        assertEquals(strayBase, applyConflictResolutions(parsed, emptyMap()))
    }
}
