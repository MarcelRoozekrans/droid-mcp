package io.github.droidmcp.tools

import io.github.droidmcp.mcp.ToolError

/**
 * Expands a device-pixel box into tap points.
 *
 * "center" returns the exact midpoint of the box; "plus" returns the midpoint plus four points at
 * quarter-width/quarter-height offsets, all still inside the box. Duplicate points are removed so
 * a tiny box still taps once per unique spot.
 */
internal fun areaTapPoints(region: ImageRegion, pattern: String): List<Pair<Int, Int>> {
    val cx = region.x + region.w / 2
    val cy = region.y + region.h / 2
    val center = cx to cy
    if (pattern == "center") return listOf(center)
    if (pattern != "plus") throw ToolError("pattern must be center or plus")
    val dx = region.w / 4
    val dy = region.h / 4
    val points = LinkedHashSet<Pair<Int, Int>>()
    points += center
    if (dx > 0) {
        points += (cx - dx) to cy
        points += (cx + dx) to cy
    }
    if (dy > 0) {
        points += cx to (cy - dy)
        points += cx to (cy + dy)
    }
    return points.toList()
}
