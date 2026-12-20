package io.github.droidmcp.tools

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Turns a screenshot's ARGB pixels into a compact text state: bottom order-bar yellowness, small
 * saturated-red blobs (red-dot candidates) with grid cells, and a dHash for cheap change detection.
 * Pure Kotlin with no Android types so it is unit tested on the JVM.
 */
object ScreenSense {
    class Result(val hash: String, val json: String)

    private class Blob(val x: Int, val y: Int, val cell: String, val n: Int, val w: Int, val h: Int)

    private fun r(p: Int) = (p shr 16) and 0xFF
    private fun g(p: Int) = (p shr 8) and 0xFF
    private fun b(p: Int) = p and 0xFF

    private fun isRed(p: Int) = r(p) > 175 && g(p) < 95 && b(p) < 105 && (r(p) - g(p)) > 95
    private fun isYellow(p: Int) = r(p) > 170 && g(p) > 130 && b(p) < 110 && (r(p) + g(p)) > (2 * b(p) + 60)

    fun analyze(
        pixels: IntArray,
        width: Int,
        height: Int,
        step: Int = 4,
        minSamples: Int = 4,
        prevHash: String? = null,
    ): Result {
        require(pixels.size == width * height) { "pixel buffer does not match ${width}x$height" }
        val s = step.coerceIn(2, 12)
        val minS = minSamples.coerceIn(1, 50)
        val yellow = yellowFraction(pixels, width, height)
        val blobs = redBlobs(pixels, width, height, s, minS)
        val hash = dHash(pixels, width, height)

        val sb = StringBuilder(256)
        sb.append("{\"width\":").append(width).append(",\"height\":").append(height)
        sb.append(",\"yellowBar\":").append(String.format(Locale.US, "%.2f", yellow))
        sb.append(",\"yellowBarOn\":").append(yellow >= 0.30)
        sb.append(",\"hash\":\"").append(hash).append('"')
        // Without a caller-supplied baseline there is nothing to compare against. Tracking a baseline
        // on the shared tool instance would let one caller advance another caller's baseline.
        sb.append(",\"changed\":").append(if (prevHash == null) "null" else (prevHash != hash).toString())
        sb.append(",\"redDots\":[")
        blobs.forEachIndexed { i, bl ->
            if (i > 0) sb.append(',')
            sb.append("{\"x\":").append(bl.x).append(",\"y\":").append(bl.y)
            sb.append(",\"cell\":\"").append(bl.cell).append("\",\"n\":").append(bl.n)
            sb.append(",\"w\":").append(bl.w).append(",\"h\":").append(bl.h).append('}')
        }
        sb.append("]}")
        return Result(hash, sb.toString())
    }

    /** Fraction of yellow pixels in the bottom order-bar strip of the base HUD. */
    private fun yellowFraction(px: IntArray, w: Int, h: Int): Double {
        val y0 = 2365 * h / 2712
        val y1 = 2475 * h / 2712
        val x0 = 60 * w / 1220
        val x1 = 1160 * w / 1220
        val dy = max(1, 5 * h / 2712)
        val dx = max(1, 8 * w / 1220)
        var count = 0
        var total = 0
        var y = y0
        while (y <= y1 && y < h) {
            var x = x0
            while (x < x1 && x < w) {
                total++
                if (isYellow(px[y * w + x])) count++
                x += dx
            }
            y += dy
        }
        return if (total == 0) 0.0 else count.toDouble() / total
    }

    private fun redBlobs(px: IntArray, w: Int, h: Int, s: Int, minSamples: Int): List<Blob> {
        // Ceil division so a frame edge strip not aligned to the step is still sampled.
        val cols = max(1, (w + s - 1) / s)
        val rows = max(1, (h + s - 1) / s)
        val mask = BooleanArray(cols * rows)
        for (gy in 0 until rows) {
            val y = min(h - 1, gy * s + s / 2)
            for (gx in 0 until cols) {
                val x = min(w - 1, gx * s + s / 2)
                mask[gy * cols + gx] = isRed(px[y * w + x])
            }
        }
        val seen = BooleanArray(cols * rows)
        val stack = IntArray(cols * rows)
        val out = ArrayList<Blob>()
        val maxW = max(16, 120 * w / 1220)
        val maxH = max(16, 120 * h / 2712)
        val dx = intArrayOf(1, -1, 0, 0, 1, -1, 1, -1)
        val dy = intArrayOf(0, 0, 1, -1, 1, 1, -1, -1)
        for (gy in 0 until rows) for (gx in 0 until cols) {
            val start = gy * cols + gx
            if (!mask[start] || seen[start]) continue
            var top = 0
            stack[top++] = start
            seen[start] = true
            var n = 0
            var sx = 0
            var sy = 0
            var minX = gx
            var maxX = gx
            var minY = gy
            var maxY = gy
            while (top > 0) {
                val p = stack[--top]
                val cx = p % cols
                val cy = (p - cx) / cols
                n++
                sx += cx
                sy += cy
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy
                for (k in 0 until 8) {
                    val nx = cx + dx[k]
                    val ny = cy + dy[k]
                    if (nx < 0 || ny < 0 || nx >= cols || ny >= rows) continue
                    val ni = ny * cols + nx
                    if (mask[ni] && !seen[ni]) {
                        seen[ni] = true
                        stack[top++] = ni
                    }
                }
            }
            val bw = (maxX - minX + 1) * s
            val bh = (maxY - minY + 1) * s
            if (n < minSamples || bw > maxW || bh > maxH) continue
            // Clamp to the frame: with ceil division the last cell's center can reach w or h.
            val x = min(w - 1, ((sx.toDouble() / n) * s + s / 2.0).roundToInt())
            val y = min(h - 1, ((sy.toDouble() / n) * s + s / 2.0).roundToInt())
            val col = min(11, max(0, x * 12 / w))
            val row = min(24, max(1, y * 24 / h + 1))
            out += Blob(x, y, "${('A' + col)}$row", n, bw, bh)
        }
        return out
    }

    /** 8x8 dHash over a 9x8 grayscale thumbnail of the frame. */
    private fun dHash(px: IntArray, w: Int, h: Int): String {
        val tw = 9
        val th = 8
        val luma = DoubleArray(tw * th)
        for (ty in 0 until th) for (tx in 0 until tw) {
            val x0 = tx * w / tw
            val x1 = max(x0 + 1, (tx + 1) * w / tw)
            val y0 = ty * h / th
            val y1 = max(y0 + 1, (ty + 1) * h / th)
            val sx = max(1, (x1 - x0) / 6)
            val sy = max(1, (y1 - y0) / 6)
            var sum = 0.0
            var cnt = 0
            var y = y0
            while (y < y1) {
                var x = x0
                while (x < x1) {
                    val p = px[y * w + x]
                    sum += r(p) * 0.299 + g(p) * 0.587 + b(p) * 0.114
                    cnt++
                    x += sx
                }
                y += sy
            }
            luma[ty * tw + tx] = if (cnt == 0) 0.0 else sum / cnt
        }
        var hash = 0L
        var bit = 0
        for (ty in 0 until th) for (tx in 0 until tw - 1) {
            if (luma[ty * tw + tx] < luma[ty * tw + tx + 1]) hash = hash or (1L shl bit)
            bit++
        }
        return java.lang.Long.toHexString(hash).padStart(16, '0')
    }

    /**
     * Downscaled luma snapshot used to find what changed between screenshots. Each cell is the
     * average luma of a [scale]x[scale] device-pixel block; it is pure data so it can be compared
     * and unit tested on the JVM.
     */
    class FrameSnapshot internal constructor(
        val width: Int,
        val height: Int,
        val scale: Int,
        val cols: Int,
        val rows: Int,
        internal val luma: ByteArray,
    )

    data class ChangedRegion(val x: Int, val y: Int, val w: Int, val h: Int, val cells: Int)

    fun snapshot(pixels: IntArray, width: Int, height: Int, scale: Int = 4): FrameSnapshot {
        require(pixels.size == width * height) { "pixel buffer does not match ${width}x$height" }
        val s = scale.coerceIn(2, 16)
        val cols = (width + s - 1) / s
        val rows = (height + s - 1) / s
        val luma = ByteArray(cols * rows)
        for (cy in 0 until rows) {
            val y0 = cy * s
            val y1 = min(height, y0 + s)
            for (cx in 0 until cols) {
                val x0 = cx * s
                val x1 = min(width, x0 + s)
                var sum = 0
                var n = 0
                for (y in y0 until y1) {
                    val row = y * width
                    for (x in x0 until x1) {
                        val p = pixels[row + x]
                        sum += (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
                        n++
                    }
                }
                luma[cy * cols + cx] = (if (n == 0) 0 else sum / n).toByte()
            }
        }
        return FrameSnapshot(width, height, s, cols, rows, luma)
    }

    /**
     * Bounding box of the device-pixel cells whose average luma changed by at least [threshold]
     * between [previous] and [current], expanded by [padding] on every side and clamped to the
     * frame. Null when nothing changed or the snapshots cannot be compared.
     */
    fun changedRegion(
        previous: FrameSnapshot,
        current: FrameSnapshot,
        threshold: Int = 12,
        padding: Int = 24,
    ): ChangedRegion? {
        if (previous.width != current.width || previous.height != current.height ||
            previous.scale != current.scale || previous.cols != current.cols || previous.rows != current.rows
        ) return null
        val cols = current.cols
        var minCx = cols
        var minCy = current.rows
        var maxCx = -1
        var maxCy = -1
        var cells = 0
        for (cy in 0 until current.rows) {
            val row = cy * cols
            for (cx in 0 until cols) {
                val diff = kotlin.math.abs(
                    (current.luma[row + cx].toInt() and 0xFF) - (previous.luma[row + cx].toInt() and 0xFF),
                )
                if (diff >= threshold) {
                    cells++
                    if (cx < minCx) minCx = cx
                    if (cx > maxCx) maxCx = cx
                    if (cy < minCy) minCy = cy
                    if (cy > maxCy) maxCy = cy
                }
            }
        }
        if (cells == 0) return null
        val s = current.scale
        val x0 = max(0, minCx * s - padding)
        val y0 = max(0, minCy * s - padding)
        val x1 = min(current.width, (maxCx + 1) * s + padding)
        val y1 = min(current.height, (maxCy + 1) * s + padding)
        return ChangedRegion(x0, y0, x1 - x0, y1 - y0, cells)
    }
}
