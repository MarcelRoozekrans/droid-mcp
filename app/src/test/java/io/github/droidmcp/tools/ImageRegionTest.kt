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

    @Test fun rejectsRegionsOutsideTheFrame() {
        val e = assertThrows(ToolError::class.java) { parseRegion("1000,20,300,400", 1220, 2712) }
        assertTrue(e.message!!.contains("outside"))
        assertThrows(ToolError::class.java) { parseRegion("-1,20,300,400", 1220, 2712) }
        assertThrows(ToolError::class.java) { parseRegion("10,2500,300,400", 1220, 2712) }
        // x + w and y + h must not overflow into a passing check.
        assertThrows(ToolError::class.java) { parseRegion("1,0,2147483647,1", 1220, 2712) }
        assertThrows(ToolError::class.java) { parseRegion("0,1,1,2147483647", 1220, 2712) }
    }
}
