package com.example.p2pcodec2

import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class InteractionValidationTest {
    @Test fun newPinCanAlwaysBeEnteredByTheUnlockScreen() {
        assertFalse(InteractionValidation.isNewPinValid("123"))
        assertTrue(InteractionValidation.isNewPinValid("1234"))
        assertTrue(InteractionValidation.isNewPinValid("12345678"))
        assertFalse(InteractionValidation.isNewPinValid("123456789"))
        assertFalse(InteractionValidation.isNewPinValid("12ab"))
    }

    @Test fun messageLimitMatchesEncryptedFirestorePayloadBoundary() {
        val maximum = "a".repeat(12272)
        assertTrue(InteractionValidation.isMessageWithinLimit(maximum))
        assertEquals(16384, encryptedLength(maximum))
        assertFalse(InteractionValidation.isMessageWithinLimit(maximum + "a"))
        assertTrue(encryptedLength(maximum + "a") > 16384)
    }

    @Test fun unicodeIsMeasuredInUtf8BytesBeforeQueueing() {
        val maximum = "🙂".repeat(3068)
        assertTrue(InteractionValidation.isMessageWithinLimit(maximum))
        assertFalse(InteractionValidation.isMessageWithinLimit(maximum + "я"))
        assertTrue(InteractionValidation.isMessageWithinLimit("я".repeat(6136)))
        assertFalse(InteractionValidation.isMessageWithinLimit("я".repeat(6137)))
    }

    @Test fun malformedContactAndNotificationPathsCannotReachFirestoreDocument() {
        listOf("", "ABC", "alice/name", "A".repeat(33), "g:ABCD", "abcd", " AB12 ")
            .forEach { assertFalse(it, InteractionValidation.isContactId(it)) }
        listOf("AB12", "A".repeat(32)).forEach {
            assertTrue(it, InteractionValidation.isContactId(it))
            assertTrue(it, InteractionValidation.isChatId(it))
        }
        assertTrue(InteractionValidation.isChatId("g:ABC1-234"))
        assertFalse(InteractionValidation.isChatId("g:ABC1/234"))
        assertFalse(InteractionValidation.isChatId("g:"))
    }

    @Test fun groupCreateAndEditFollowCallableNameAndRosterContract() {
        val members = (1..100).map { "U%03d".format(it) }
        assertTrue(InteractionValidation.isGroupInputValid("n".repeat(128), members, "U001"))
        assertFalse(InteractionValidation.isGroupInputValid("n".repeat(129), members, "U001"))
        assertFalse(InteractionValidation.isGroupInputValid(" name ", members, "U001"))
        assertFalse(InteractionValidation.isGroupInputValid("", members, "U001"))
        assertFalse(InteractionValidation.isGroupInputValid("name", members + "U101", "U001"))
        assertFalse(InteractionValidation.isGroupInputValid("name", listOf("U001", "U001"), "U001"))
        assertFalse(InteractionValidation.isGroupInputValid("name", listOf("BAD/ID", "U001"), "U001"))
        assertFalse(InteractionValidation.isGroupInputValid("name", listOf("U002"), "U001"))
    }

    @Test fun renamingGroupRetainsMembersOutsideLocalContactsAndExcludesSelfFromChoices() {
        val members = listOf("SELF", "ABCD", "LOST")
        val choices = InteractionValidation.groupCandidates(members, setOf("ABCD", "NEW1", "SELF"), "SELF")
        assertEquals(listOf("ABCD", "LOST", "NEW1"), choices)
        val checked = choices.filter { it in members }
        assertEquals(members.toSet(), (checked + "SELF").toSet())
        assertTrue(InteractionValidation.isGroupInputValid("New name", checked + "SELF", "SELF"))
    }

    private fun encryptedLength(text: String): Int =
        Base64.getEncoder().encodeToString(ByteArray(text.toByteArray(Charsets.UTF_8).size + 16)).length
}
