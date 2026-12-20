package io.github.droidmcp.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenSenseTest {
    private val w = 1220
    private val h = 2712

    private fun dark() = IntArray(w * h) { 0xFF202020.toInt() }

    private fun yellow(p: Int) = (0xFFF0C020).toInt()
    private fun red() = 0xFFE02020.toInt()

    private fun fill(px: IntArray, x0: Int, y0: Int, x1: Int, y1: Int, color: Int) {
        for (y in y0 until y1) for (x in x0 until x1) px[y * w + x] = color
    }

    @Test fun aDarkScreenHasNoYellowBarAndNoRedDots() {
        val r = ScreenSense.analyze(dark(), w, h)
        assertTrue(r.json.contains("\"yellowBarOn\":false"))
        assertTrue(r.json.contains("\"yellowBar\":0.00"))
        assertTrue(r.json.contains("\"redDots\":[]"))
        assertTrue(r.json.contains("\"changed\":null"))
        assertEquals(16, r.hash.length)
    }

    @Test fun aYellowBottomBarIsReportedOn() {
        val px = dark()
        fill(px, 60, 2365, 1160, 2476, yellow(0))
        val r = ScreenSense.analyze(px, w, h)
        assertTrue(r.json.contains("\"yellowBarOn\":true"))
        assertTrue(r.json.contains("\"redDots\":[]"))
    }

    @Test fun aSmallRedDotIsReportedWithItsGridCell() {
        val px = dark()
        fill(px, 100, 200, 120, 220, red())
        val r = ScreenSense.analyze(px, w, h)
        // (110, 210) is column B (101..203) and row 2 (113..226)
        assertTrue(r.json, r.json.contains("{\"x\":110,\"y\":210,\"cell\":\"B2\",\"n\":25,\"w\":20,\"h\":20}"))
    }

    @Test fun aHugeRedAreaIsIgnoredButSmallDotsAreKept() {
        val px = dark()
        fill(px, 100, 200, 260, 360, red()) // 160px square, larger than the blob limit
        fill(px, 700, 700, 716, 716, red()) // 16px dot
        val r = ScreenSense.analyze(px, w, h)
        // (708, 708) is column G (610..711) and row 7 (679..791)
        assertTrue(r.json, r.json.contains("\"cell\":\"G7\""))
        assertFalse(r.json.contains("\"cell\":\"B2\""))
    }

    @Test fun changedIsTrueOnlyWhenTheHashDiffers() {
        val px = dark()
        val first = ScreenSense.analyze(px, w, h, prevHash = "ffffffffffffffff")
        assertTrue(first.json.contains("\"changed\":true"))
        val same = ScreenSense.analyze(px, w, h, prevHash = first.hash)
        assertTrue(same.json.contains("\"changed\":false"))
        fill(px, 400, 1000, 800, 1500, yellow(0)) // a bright block produces real edge gradients
        val moved = ScreenSense.analyze(px, w, h, prevHash = first.hash)
        assertTrue(moved.json.contains("\"changed\":true"))
    }

    @Test fun aTinyRedDotCanFallBetweenHashSamplesSoChangedIsApproximate() {
        val px = dark()
        val before = ScreenSense.analyze(px, w, h)
        fill(px, 100, 200, 120, 220, red()) // 20x20 dot, same as the blob test above
        val after = ScreenSense.analyze(px, w, h, prevHash = before.hash)
        // redDots sees the blob, but the dot misses every dHash sample point, so the hash is unchanged.
        assertTrue(after.json, after.json.contains("\"cell\":\"B2\""))
        assertTrue(after.json, after.json.contains("\"changed\":false"))
        assertEquals(before.hash, after.hash)
    }

    @Test fun snapshotAndChangedRegionFindTheChangedArea() {
        val w2 = 200
        val h2 = 200
        val base = IntArray(w2 * h2) { 0xFF202020.toInt() }
        val before = ScreenSense.snapshot(base, w2, h2, scale = 4)
        val changed = base.copyOf()
        for (y in 100 until 140) for (x in 60 until 100) changed[y * w2 + x] = 0xFFFFFFFF.toInt()
        val after = ScreenSense.snapshot(changed, w2, h2, scale = 4)
        val diff = ScreenSense.changedRegion(before, after, padding = 12)!!
        assertTrue("x=${diff.x}", diff.x <= 60)
        assertTrue("y=${diff.y}", diff.y <= 100)
        assertTrue("right=${diff.x + diff.w}", diff.x + diff.w >= 100)
        assertTrue("bottom=${diff.y + diff.h}", diff.y + diff.h >= 140)
        assertTrue(diff.cells > 0)
        assertEquals(null, ScreenSense.changedRegion(before, before))
    }

    @Test fun changedRegionIsNullForIncompatibleSnapshots() {
        val a = ScreenSense.snapshot(IntArray(100) { 0xFF202020.toInt() }, 10, 10, scale = 4)
        val b = ScreenSense.snapshot(IntArray(400) { 0xFF202020.toInt() }, 20, 20, scale = 4)
        assertEquals(null, ScreenSense.changedRegion(a, b))
    }

    @Test fun theLastPartialSamplingCellIsSweptAndItsBlobCenterStaysInsideTheFrame() {
        // 98 is not a multiple of step 6: floor division would leave the last 2 columns unsampled.
        val w2 = 98
        val h2 = 98
        val px = IntArray(w2 * h2) { 0xFF202020.toInt() }
        for (y in 0 until 12) px[y * w2 + 97] = red() // red strip in the rightmost column
        val r = ScreenSense.analyze(px, w2, h2, step = 6, minSamples = 2)
        // Two vertical samples at the clamped last column (97, 3) and (97, 9); the unclamped formula
        // would report x = 99, outside the 98px frame.
        assertTrue(r.json, r.json.contains("{\"x\":97,\"y\":6,\"cell\":\"L2\",\"n\":2,\"w\":6,\"h\":12}"))
    }
}
