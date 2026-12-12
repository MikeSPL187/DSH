package com.dsh.feature.sessions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave6DrawerLogicTest {

    @Test
    fun `parseFtsHighlightSegments extracts highlighted Russian and English spans`() {
        val segments = parseFtsHighlightSegments("…проверить «SQLite FTS4» и «поиск» в базе…")
        assertEquals(
            listOf(
                "…проверить " to false,
                "SQLite FTS4" to true,
                " и " to false,
                "поиск" to true,
                " в базе…" to false,
            ),
            segments,
        )
    }

    @Test
    fun `parseFtsHighlightSegments handles unclosed delimiter safely`() {
        val segments = parseFtsHighlightSegments("текст «незакрытый")
        assertEquals(listOf("текст " to false, "«незакрытый" to false), segments)
    }

    @Test
    fun `filterDrawerSessionsByFolder filters strictly when folder selected`() {
        val s1 = DrawerSession("1", "Work", "10:00", 10L, folderId = "f1", tags = listOf("api"))
        val s2 = DrawerSession("2", "Home", "11:00", 20L, folderId = "f2")
        val s3 = DrawerSession("3", "Quick", "12:00", 30L, folderId = null, isDirectChat = true)
        val all = listOf(s1, s2, s3)

        assertEquals(3, filterDrawerSessionsByFolder(all, null).size)
        assertEquals(listOf(s1), filterDrawerSessionsByFolder(all, "f1"))
        assertEquals(listOf(s2), filterDrawerSessionsByFolder(all, "f2"))
        assertTrue(filterDrawerSessionsByFolder(all, "missing").isEmpty())
    }

    @Test
    fun `drawerWave6Props defaults keep coding mode enabled and incognito off`() {
        val props = DrawerWave6Props()
        assertTrue(props.isCodingMode)
        assertFalse(props.showBookmarks)
        assertFalse(props.incognitoActive)
    }
}
