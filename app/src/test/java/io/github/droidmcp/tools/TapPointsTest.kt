package io.github.droidmcp.tools

import io.github.droidmcp.mcp.ToolError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TapPointsTest {
    @Test fun parsesSemicolonSeparatedPoints() {
        assertEquals(listOf(380 to 2428, 380 to 2428), parsePoints("380,2428;380,2428"))
    }

    @Test fun acceptsWhitespaceNewlinesAndTrailingSeparators() {
        assertEquals(
            listOf(10 to 20, 30 to 40, 50 to 60),
            parsePoints(" 10 , 20 ;\n30,40\n50,60 ; "),
        )
    }

    @Test fun rejectsEmptyInput() {
        val e = assertThrows(ToolError::class.java) { parsePoints(" ; ") }
        assertTrue(e.message!!.contains("empty"))
    }

    @Test fun rejectsMalformedPoints() {
        assertThrows(ToolError::class.java) { parsePoints("12") }
        assertThrows(ToolError::class.java) { parsePoints("12,34,56") }
        assertThrows(ToolError::class.java) { parsePoints("a,34") }
        assertThrows(ToolError::class.java) { parsePoints("12,b") }
    }

    @Test fun rejectsMoreThanTheMaximum() {
        val tooMany = (1..MAX_TAP_POINTS + 1).joinToString(";") { "1,2" }
        val e = assertThrows(ToolError::class.java) { parsePoints(tooMany) }
        assertTrue(e.message!!.contains(MAX_TAP_POINTS.toString()))
        assertEquals(MAX_TAP_POINTS, parsePoints((1..MAX_TAP_POINTS).joinToString(";") { "1,2" }).size)
    }

    @Test fun deniedTapMessageKeepsTheDenialAndTheCompletedProgress() {
        val denial = "The phone's owner denied this action on the device. Do not retry it unless they ask you to."
        val msg = tapDeniedMessage(denial, 500, 600, 2, 5)
        assertTrue(msg.startsWith(denial))
        assertTrue(msg.contains("500,600"))
        assertTrue(msg.contains("2 of 5"))
    }

    @Test fun cancelledTapMessageNamesTheNextPointAndTheAppliedCount() {
        val msg = tapCancelledMessage(500, 600, 2, 5)
        assertEquals("Tap batch cancelled before point 500,600 after 2 of 5 taps were applied.", msg)
    }

    @Test fun timedOutTapMessageKeepsTheCompletedPrefixAndUnknownOutcome() {
        val msg = tapTimedOutMessage(500, 600, 2, 5)
        assertTrue(msg.contains("500,600"))
        assertTrue(msg.contains("2 of 5 taps completed"))
        assertTrue(msg.contains("outcome is unknown"))
        assertTrue(msg.contains("remaining taps were not sent"))
    }

    @Test fun validateRejectsAnyPointOutsideTheScreenBeforeTapping() {
        validatePoints(listOf(0 to 0, 1219 to 2711), 1220, 2712)
        val neg = assertThrows(ToolError::class.java) { validatePoints(listOf(10 to 10, -1 to 5), 1220, 2712) }
        assertTrue(neg.message!!.contains("-1,5"))
        assertThrows(ToolError::class.java) { validatePoints(listOf(1220 to 0), 1220, 2712) }
        assertThrows(ToolError::class.java) { validatePoints(listOf(0 to 2712), 1220, 2712) }
    }
}
