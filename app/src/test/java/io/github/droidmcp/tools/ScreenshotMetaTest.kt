package io.github.droidmcp.tools

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotMetaTest {
    private fun scale(meta: String, name: String): Double =
        Regex("\"$name\":([-0-9.Ee]+)").find(meta)!!.groupValues[1].toDouble()

    @Test fun fullFrameReportsZeroOffsetAndExactRatios() {
        // 1220x2712 screen capped at 1024 -> 461x1024, the tier the model uses for full frames.
        val meta = screenshotMetadata(ImageRegion(0, 0, 1220, 2712), 461, 1024)
        assertTrue(meta.contains("\"region\":\"0,0,1220,2712\""))
        assertTrue(meta.contains("\"image\":\"461x1024\""))
        assertEquals(461.0 / 1220, scale(meta, "scale_x"), 1e-12)
        assertEquals(1024.0 / 2712, scale(meta, "scale_y"), 1e-12)
        assertFalse(meta.contains("changed"))
    }

    @Test fun otherMaxSizeTierDoesNotReuseThe1024Factor() {
        // The same full frame at max_size 900 is 405x900; the y factor is 900/2712, not 1024/2712.
        val meta = screenshotMetadata(ImageRegion(0, 0, 1220, 2712), 405, 900)
        assertTrue(meta.contains("\"image\":\"405x900\""))
        assertEquals(405.0 / 1220, scale(meta, "scale_x"), 1e-12)
        assertEquals(900.0 / 2712, scale(meta, "scale_y"), 1e-12)
        assertTrue(abs(scale(meta, "scale_y") - 1024.0 / 2712) > 0.04)
    }

    @Test fun cropKeepsRegionOffsetAndIndependentDimensionScales() {
        val meta = screenshotMetadata(ImageRegion(300, 600, 620, 900), 353, 512)
        assertTrue(meta.contains("\"region\":\"300,600,620,900\""))
        assertTrue(meta.contains("\"image\":\"353x512\""))
        assertEquals(353.0 / 620, scale(meta, "scale_x"), 1e-12)
        assertEquals(512.0 / 900, scale(meta, "scale_y"), 1e-12)
    }

    @Test fun optionalChangeFieldsAppearOnlyWhenSet() {
        val meta = screenshotMetadata(
            ImageRegion(0, 0, 1220, 2712), 461, 1024,
            changed = true, cells = 12, baseline = "first",
        )
        assertTrue(meta.contains("\"changed\":true"))
        assertTrue(meta.contains("\"cells\":12"))
        assertTrue(meta.contains("\"baseline\":\"first\""))
    }
}
