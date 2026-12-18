package io.github.droidmcp.tools

import io.github.droidmcp.mcp.ToolError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AppMatchTest {
    private val apps = listOf(
        "WhatsApp" to "com.whatsapp",
        "WhatsApp Business" to "com.whatsapp.w4b",
        "Settings" to "com.android.settings",
        "Camera" to "com.android.camera2",
        "Calendar" to "com.google.android.calendar",
    )

    @Test fun exactPackageWins() {
        assertEquals("WhatsApp" to "com.whatsapp", matchApp(apps, "com.whatsapp"))
    }

    @Test fun exactLabelWinsOverAPartialMatch() {
        assertEquals("WhatsApp" to "com.whatsapp", matchApp(apps, "whatsapp"))
    }

    @Test fun uniquePartialLabelIsEnough() {
        assertEquals("Camera" to "com.android.camera2", matchApp(apps, "cam"))
    }

    @Test fun surroundingWhitespaceIsIgnored() {
        assertEquals("Settings" to "com.android.settings", matchApp(apps, "  Settings  "))
    }

    @Test fun ambiguousQueriesListTheCandidates() {
        val e = assertThrows(ToolError::class.java) { matchApp(apps, "what") }
        assertTrue(e.message!!.contains("ambiguous"))
        assertTrue(e.message!!.contains("WhatsApp (com.whatsapp)"))
        assertTrue(e.message!!.contains("WhatsApp Business (com.whatsapp.w4b)"))
    }

    @Test fun unknownQueriesPointAtListApps() {
        val e = assertThrows(ToolError::class.java) { matchApp(apps, "zzz") }
        assertTrue(e.message!!.contains("No app matches 'zzz'"))
        assertTrue(e.message!!.contains("list_apps"))
    }
}
