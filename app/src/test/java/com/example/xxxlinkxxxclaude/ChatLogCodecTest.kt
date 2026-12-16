package com.example.p2pcodec2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatLogCodecTest {
    @Test
    fun splitLogLines_keepsMultilineTimestampedEntriesTogether() {
        val log = "Alice|msg-1: first line\nsecond line\t1733262000000\n" +
            "Me|msg-2: reply\t1733262001000\n"

        assertEquals(
            listOf(
                "Alice|msg-1: first line\nsecond line\t1733262000000",
                "Me|msg-2: reply\t1733262001000"
            ),
            splitLogLines(log)
        )
    }

    @Test
    fun splitLogLines_splitsLegacyNewlinesAndDropsBlankBodies() {
        val log = "Alice|blank:   \t1733262000000\n" +
            "Me: \n" +
            "Alice: legacy body\n" +
            "malformed legacy entry"

        assertEquals(
            listOf("Alice: legacy body", "malformed legacy entry"),
            splitLogLines(log)
        )
        assertTrue(isBlankEntry("Alice|blank:   \t1733262000000"))
        assertFalse(isBlankEntry("Alice: legacy body"))
    }

    @Test
    fun lineFields_preserveMalformedAndMissingTimestampBehavior() {
        assertEquals("Alice: body", lineText("Alice: body\tnot-a-number"))
        assertEquals(0L, lineTimestamp("Alice: body\tnot-a-number"))
        assertEquals("Alice: body", lineText("Alice: body"))
        assertEquals(0L, lineTimestamp("Alice: body"))
    }

    @Test
    fun lineMsgId_distinguishesEmbeddedAndLegacyFormats() {
        assertEquals("msg-1", lineMsgId("Alice|msg-1: body\t1733262000000"))
        assertEquals("msg-1", lineMsgId("Работа: Анна|msg-1: body\t1733262000000"))
        assertTrue(lineHasMessageId("Alice|msg-1: body\t1733262000000", "msg-1"))
        assertFalse(lineHasMessageId("Alice|msg-10: body\t1733262000000", "msg-1"))
        assertNull(lineMsgId("Alice: body\t1733262000000"))
        assertNull(lineMsgId("Alice|   : body\t1733262000000"))
    }

    @Test
    fun parseLineAuthorText_trimsLeadingWhitespaceAndKeepsBody() {
        val line = "   Alice|msg-1:  body with leading space\t1733262000000"

        assertEquals("Alice" to " body with leading space", parseLineAuthorText(line))
        assertEquals("msg-1", lineMsgId(line))
        assertEquals(
            "Работа: Анна" to " body",
            parseLineAuthorText("Работа: Анна|msg-1:  body\t1733262000000")
        )
        assertEquals("" to "malformed entry", parseLineAuthorText("   malformed entry"))
    }
}
