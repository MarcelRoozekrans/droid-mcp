package io.github.droidmcp.tools

import io.github.droidmcp.mcp.ToolError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TapAreaTest {
    @Test fun centerIsTheBoxMidpoint() {
        assertEquals(listOf(910 to 910), areaTapPoints(ImageRegion(700, 700, 420, 420), "center"))
        assertEquals(listOf(500 to 400), areaTapPoints(ImageRegion(0, 0, 1001, 801), "center"))
    }

    @Test fun plusAddsFourQuarterOffsetPointsInsideTheBox() {
        val pts = areaTapPoints(ImageRegion(700, 700, 420, 420), "plus")
        assertEquals(5, pts.size)
        assertEquals(910 to 910, pts[0])
        assertTrue(pts.containsAll(listOf(805 to 910, 1015 to 910, 910 to 805, 910 to 1015)))
    }

    @Test fun tinyBoxDeduplicatesPoints() {
        assertEquals(listOf(10 to 20), areaTapPoints(ImageRegion(9, 19, 2, 2), "plus"))
    }

    @Test fun rejectsUnknownPattern() {
        assertThrows(ToolError::class.java) { areaTapPoints(ImageRegion(0, 0, 100, 100), "grid") }
    }
}
