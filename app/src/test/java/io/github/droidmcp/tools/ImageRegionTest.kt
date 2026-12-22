package io.github.droidmcp.tools

import io.github.droidmcp.mcp.ToolError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageRegionTest {
    @Test fun parsesAValidRegion() {
        assertEquals(ImageRegion(10, 20, 300, 400), parseRegion("10, 20, 300, 400", 1220, 2712))
        assertEquals(ImageRegion(0, 0, 1220, 2712), parseRegion("0,0,1220,2712", 1220, 2712))
    }

    @Test fun rejectsMalformedRegions() {
        assertThrows(ToolError::class.java) { parseRegion("10,20,300", 1220, 2712) }
        assertThrows(ToolError::class.java) { parseRegion("10,20,300,400,5", 1220, 2712) }
        assertThrows(ToolError::class.java) { parseRegion("a,20,300,400", 1220, 2712) }
    }

    @Test fun rejectsEmptyOrNegativeSizes() {
        assertThrows(ToolError::class.java) { parseRegion("10,20,0,400", 1220, 2712) }
        assertThrows(ToolError::class.java) { parseRegion("10,20,300,-4", 1220, 2712) }
    }

    @Test fun clampsARegionPartlyOutsideTheFrame() {
        // The two regions tab 4 failed on: both extend past the 2712px height.
        assertEquals(ImageRegion(0, 2350, 1000, 362), parseRegion("0,2350,1000,400", 1220, 2712))
        assertEquals(ImageRegion(0, 2380, 1220, 332), parseRegion("0,2380,1220,340", 1220, 2712))
        assertEquals(ImageRegion(0, 100, 100, 200), parseRegion("-50,100,150,200", 1220, 2712))
        assertEquals(ImageRegion(1000, 20, 220, 400), parseRegion("1000,20,300,400", 1220, 2712))
        // Overflowing widths/heights clamp instead of wrapping.
        assertEquals(ImageRegion(1, 0, 1219, 1), parseRegion("1,0,2147483647,1", 1220, 2712))
        assertEquals(ImageRegion(0, 1, 1, 2711), parseRegion("0,1,1,2147483647", 1220, 2712))
    }

    @Test fun rejectsRegionsThatDoNotOverlapTheFrame() {
        val e = assertThrows(ToolError::class.java) { parseRegion("2000,20,300,400", 1220, 2712) }
        assertTrue(e.message!!.contains("does not overlap"))
        assertThrows(ToolError::class.java) { parseRegion("0,3000,300,400", 1220, 2712) }
        assertThrows(ToolError::class.java) { parseRegion("-500,0,300,400", 1220, 2712) }
    }
}
