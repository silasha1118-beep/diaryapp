package com.silasha.diaryvault.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemorialChatErrorsTest {
    @Test
    fun opaque_rawFirebaseEnumNames() {
        assertTrue(MemorialChatErrors.isOpaqueFirebaseMessage("INTERNAL"))
        assertTrue(MemorialChatErrors.isOpaqueFirebaseMessage("internal"))
        assertTrue(MemorialChatErrors.isOpaqueFirebaseMessage("UNAVAILABLE"))
        assertTrue(MemorialChatErrors.isOpaqueFirebaseMessage("DEADLINE_EXCEEDED"))
        assertTrue(MemorialChatErrors.isOpaqueFirebaseMessage(""))
        assertTrue(MemorialChatErrors.isOpaqueFirebaseMessage(null))
        assertTrue(MemorialChatErrors.isOpaqueFirebaseMessage("  "))
    }

    @Test
    fun opaque_allowsHumanDetail() {
        assertFalse(MemorialChatErrors.isOpaqueFirebaseMessage("Memorial AI is not configured"))
        assertFalse(MemorialChatErrors.isOpaqueFirebaseMessage("Failed to open author memorial space"))
    }

    @Test
    fun displayMessage_fallsBackForOpaque() {
        val err = MemorialChatException.Underlying("INTERNAL")
        assertEquals(
            "開唔到紀念空間，請再試一次。",
            MemorialChatErrors.displayMessage(err, "開唔到紀念空間，請再試一次。"),
        )
    }

    @Test
    fun displayMessage_keepsHumanDetail() {
        val err = MemorialChatException.Underlying("Failed to open author memorial space")
        assertEquals(
            "Failed to open author memorial space",
            MemorialChatErrors.displayMessage(err, "fallback"),
        )
    }

    @Test
    fun detailOrEmpty_stripsCodeNames() {
        assertEquals("", MemorialChatErrors.detailOrEmpty("INTERNAL"))
        assertEquals("ok detail", MemorialChatErrors.detailOrEmpty("ok detail"))
    }
}
