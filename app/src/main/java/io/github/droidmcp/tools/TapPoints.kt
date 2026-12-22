package io.github.droidmcp.tools

import io.github.droidmcp.mcp.ToolError

/** Maximum points one `tap_many` call accepts. */
internal const val MAX_TAP_POINTS = 100

/**
 * Parses `"x,y;x,y;..."` into screen points for `tap_many`. Semicolons or newlines separate points;
 * surrounding whitespace is ignored.
 */
internal fun parsePoints(spec: String): List<Pair<Int, Int>> {
    val points = spec.split(';', '\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { part ->
            val xy = part.split(',').map { it.trim() }
            if (xy.size != 2) throw ToolError("Each point must be x,y; got '$part'")
            val x = xy[0].toIntOrNull() ?: throw ToolError("Invalid x in point '$part'")
            val y = xy[1].toIntOrNull() ?: throw ToolError("Invalid y in point '$part'")
            x to y
        }
    if (points.isEmpty()) throw ToolError("points is empty; pass x,y pairs separated by ';', e.g. \"380,2428;380,2428\"")
    if (points.size > MAX_TAP_POINTS) throw ToolError("Too many points (${points.size}); the maximum is $MAX_TAP_POINTS")
    return points
}

/**
 * Error message when the owner denies one tap in a batch. Keeps the denial and its no-retry
 * instruction, and reports the point that was refused plus how many earlier taps were applied.
 */
internal fun tapDeniedMessage(denial: String, x: Int, y: Int, applied: Int, total: Int): String =
    "$denial (Refused point $x,$y; $applied of $total taps were already applied and stay applied.)"

/** Error message when a client cancels a batch before the next point is dispatched. */
internal fun tapCancelledMessage(x: Int, y: Int, applied: Int, total: Int): String =
    "Tap batch cancelled before point $x,$y after $applied of $total taps were applied."

/**
 * Error message when a submitted gesture's callback times out. The completed taps stay counted;
 * the outstanding point was accepted by Android but its outcome is unknown, not cancelled.
 */
internal fun tapTimedOutMessage(x: Int, y: Int, completed: Int, total: Int): String =
    "Tap gesture timed out at point $x,$y after $completed of $total taps completed. This point's outcome is unknown " +
        "(it may still be applied); the remaining taps were not sent. Check the screen before retrying."

/** Rejects any point outside a screen of [width] x [height], before the first tap is dispatched. */
internal fun validatePoints(points: List<Pair<Int, Int>>, width: Int, height: Int) {
    points.forEach { (x, y) ->
        if (x < 0 || y < 0 || x >= width || y >= height) {
            throw ToolError("Point $x,$y is outside the ${width}x${height} screen")
        }
    }
}
