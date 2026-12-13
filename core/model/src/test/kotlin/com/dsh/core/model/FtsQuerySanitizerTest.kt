package com.dsh.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FtsQuerySanitizerTest {
    @Test
    fun `sanitizes Russian and English tokens and strips FTS4 operators`() {
        assertEquals(
            """"Привет*" "мир*" "2026*"""",
            FtsQuerySanitizer.sanitize("Привет, мир! 2026"),
        )
        assertEquals(
            """"kotlin*" "room*" "fts4*" "error*" "crash*"""",
            FtsQuerySanitizer.sanitize("kotlin AND room NEAR fts4 NOT error OR \"crash\":*+-^"),
        )
        assertEquals(
            """"foo*" "bar*"""",
            FtsQuerySanitizer.sanitize("foo:bar -?"),
        )
    }

    @Test
    fun `returns null when input has only operators or whitespace`() {
        assertNull(FtsQuerySanitizer.sanitize("   "))
        assertNull(FtsQuerySanitizer.sanitize("\" * - + ^ : ( )"))
        assertNull(FtsQuerySanitizer.sanitize("AND OR NOT NEAR"))
    }
}
