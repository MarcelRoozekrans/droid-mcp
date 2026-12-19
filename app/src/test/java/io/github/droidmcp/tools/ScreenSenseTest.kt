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
        assertTrue(r.json.contains("\"changed\":false"))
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
}
