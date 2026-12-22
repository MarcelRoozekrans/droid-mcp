package io.github.droidmcp.tools

import io.github.droidmcp.mcp.ToolError

/** A crop rectangle in device screen pixels, before screenshot scaling. */
internal data class ImageRegion(val x: Int, val y: Int, val w: Int, val h: Int)

/**
 * Parses a `screenshot({ region: "x,y,w,h" })` argument and clamps it to the frame.
 * Malformed input, non-positive sizes and a rectangle that does not overlap the screen are errors;
 * a partly off-screen rectangle is clamped and the returned region is the actual crop.
 */
internal fun parseRegion(spec: String, width: Int, height: Int): ImageRegion {
    val parts = spec.split(',').map { it.trim() }
    if (parts.size != 4) throw ToolError("region must be x,y,w,h in device pixels, e.g. \"100,200,500,800\"")
    val nums = parts.map { it.toIntOrNull() ?: throw ToolError("Invalid number in region '$spec'") }
    val (x, y, w, h) = nums
    if (w <= 0 || h <= 0) throw ToolError("region width and height must be positive")

    // Clamp with Long arithmetic so x + w and y + h cannot overflow.
    val left = maxOf(0L, x.toLong())
    val top = maxOf(0L, y.toLong())
    val right = minOf(width.toLong(), x.toLong() + w.toLong())
    val bottom = minOf(height.toLong(), y.toLong() + h.toLong())
    if (right <= left || bottom <= top) {
        throw ToolError("region $x,$y,$w,$h does not overlap the ${width}x${height} screen")
    }
    return ImageRegion(left.toInt(), top.toInt(), (right - left).toInt(), (bottom - top).toInt())
}
