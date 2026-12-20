package io.github.droidmcp.tools

import io.github.droidmcp.mcp.ToolError

/** A crop rectangle in device screen pixels, before screenshot scaling. */
internal data class ImageRegion(val x: Int, val y: Int, val w: Int, val h: Int)

/** Parses a `screenshot({ region: "x,y,w,h" })` argument and checks it fits the frame. */
internal fun parseRegion(spec: String, width: Int, height: Int): ImageRegion {
    val parts = spec.split(',').map { it.trim() }
    if (parts.size != 4) throw ToolError("region must be x,y,w,h in device pixels, e.g. \"100,200,500,800\"")
    val nums = parts.map { it.toIntOrNull() ?: throw ToolError("Invalid number in region '$spec'") }
    val (x, y, w, h) = nums
    if (w <= 0 || h <= 0) throw ToolError("region width and height must be positive")
    if (x < 0 || y < 0 || x.toLong() + w > width.toLong() || y.toLong() + h > height.toLong()) {
        throw ToolError("region $x,$y,$w,$h is outside the ${width}x${height} screen")
    }
    return ImageRegion(x, y, w, h)
}
