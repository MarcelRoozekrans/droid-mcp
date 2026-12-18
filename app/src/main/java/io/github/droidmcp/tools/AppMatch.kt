package io.github.droidmcp.tools

import io.github.droidmcp.mcp.ToolError

/**
 * Resolves an app query to `(label, package)`: exact package, then exact label, then a unique
 * label substring. Ambiguous and unknown queries get a message the model can act on.
 */
internal fun matchApp(apps: List<Pair<String, String>>, query: String): Pair<String, String> {
    val q = query.trim()
    apps.firstOrNull { it.second == q }?.let { return it }
    apps.firstOrNull { it.first.equals(q, ignoreCase = true) }?.let { return it }
    val matches = apps.filter { it.first.contains(q, ignoreCase = true) }
    return when {
        matches.size == 1 -> matches[0]
        matches.isEmpty() -> throw ToolError("No app matches '$q'. Use list_apps to see what's installed.")
        else -> throw ToolError(
            "'$q' is ambiguous: " + matches.take(10).joinToString("; ") { "${it.first} (${it.second})" },
        )
    }
}
