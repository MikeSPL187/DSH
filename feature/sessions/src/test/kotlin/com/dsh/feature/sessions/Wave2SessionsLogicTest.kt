package com.dsh.feature.sessions

import com.dsh.core.model.BookmarkInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave2SessionsLogicTest {

    @Test
    fun `filterAttachableFiles strips leading at-sign and matches filename or path`() {
        val files = listOf(
            AttachableWorkspaceFile("Search.tsx", "Atlas/src/components/Search.tsx", "src / components", 120L, "/ws/Atlas/src/components/Search.tsx", isCode = true),
            AttachableWorkspaceFile("useSearch.ts", "Atlas/src/hooks/useSearch.ts", "src / hooks", 80L, "/ws/Atlas/src/hooks/useSearch.ts", isCode = true),
            AttachableWorkspaceFile("README.md", "Atlas/README.md", "", 50L, "/ws/Atlas/README.md", isCode = false),
        )
        assertEquals(3, filterAttachableFiles(files, "").size)
        assertEquals(2, filterAttachableFiles(files, "@Search").size)
        assertEquals(listOf("useSearch.ts"), filterAttachableFiles(files, "hooks").map { it.name })
        assertTrue(filterAttachableFiles(files, "@missing").isEmpty())
    }

    @Test
    fun `filterBookmarks filters by query and project map`() {
        val bookmarks = listOf(
            BookmarkInfo("h", "s1", "m1", "Search in catalog", "Use 250ms debounce", "ASSISTANT", 200L),
            BookmarkInfo("h", "s2", "m2", "Build check", "pnpm test && pnpm build", "ASSISTANT", 100L),
        )
        val projects = mapOf("s1" to "Atlas", "s2" to "Orbit")

        assertEquals(2, filterBookmarks(bookmarks, "", null, projects).size)
        assertEquals(listOf("s1"), filterBookmarks(bookmarks, "", "Atlas", projects).map { it.sessionId })
        assertEquals(listOf("s2"), filterBookmarks(bookmarks, "pnpm", null, projects).map { it.sessionId })
        assertTrue(filterBookmarks(bookmarks, "pnpm", "Atlas", projects).isEmpty())
    }

    @Test
    fun `isCodeLikeExcerpt detects shell commands and code fences`() {
        assertTrue(isCodeLikeExcerpt("pnpm test && pnpm build"))
        assertTrue(isCodeLikeExcerpt("```kotlin\nfun main() {}\n```"))
        assertTrue(isCodeLikeExcerpt("$ ./gradlew :app:testDebugUnitTest"))
        assertFalse(isCodeLikeExcerpt("Use 250 ms debounce for search requests."))
        assertFalse(isCodeLikeExcerpt(""))
    }

    @Test
    fun `cleanBookmarkCode preserves first line when multiline excerpt has no fences`() {
        assertEquals("pnpm test && pnpm build\necho done", cleanBookmarkCode("pnpm test && pnpm build\necho done"))
        assertEquals("fun main() {}", cleanBookmarkCode("```kotlin\nfun main() {}\n```"))
        assertEquals("git status", cleanBookmarkCode("```git status```"))
        assertEquals("git status", cleanBookmarkCode("  git status  "))
    }

    @Test
    fun `selectContinueWorkCard respects strict priority order`() {
        val waiting = DrawerSession("s-wait", "Waiting task", "09:41", 100L, waiting = true, projectName = "Atlas")
        val interrupted = ResumeSessionState("local-host", "s-int", "Interrupted run", "pnpm test", "Atlas")
        val latest = DrawerSession("s-lat", "Latest chat", "09:10", 90L, preview = "All green", projectName = "Atlas")

        val reviewCard = selectContinueWorkCard("Atlas", 2, waiting, interrupted, latest, "wait", "2 files", "int", "fallback")
        assertNotNull(reviewCard)
        assertEquals(ContinueWorkCardKind.REVIEW_CHANGES, reviewCard!!.kind)
        assertEquals(2, reviewCard.changedFilesCount)

        val waitCard = selectContinueWorkCard("Atlas", 0, waiting, interrupted, latest, "wait", "0", "int", "fallback")
        assertEquals(ContinueWorkCardKind.WAITING_APPROVAL, waitCard?.kind)

        val intCard = selectContinueWorkCard("Atlas", 0, null, interrupted, latest, "wait", "0", "int", "fallback")
        assertEquals(ContinueWorkCardKind.INTERRUPTED, intCard?.kind)
        assertEquals("pnpm test", intCard?.lastStep)

        val latestCard = selectContinueWorkCard("Atlas", 0, null, null, latest, "wait", "0", "int", "fallback")
        assertEquals(ContinueWorkCardKind.LATEST_CHAT, latestCard?.kind)
        assertEquals("All green", latestCard?.subtitle)

        assertNull(selectContinueWorkCard("Atlas", 0, null, null, null, "wait", "0", "int", "fallback"))
    }
}
