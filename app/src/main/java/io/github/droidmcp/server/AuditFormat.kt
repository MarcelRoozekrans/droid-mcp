package io.github.droidmcp.server

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * The argument list of an audit line.
 *
 * Typed text is private, so only its length is written. Everything else is capped, since one call's
 * arguments can otherwise fill the log.
 */
internal fun auditArgs(tool: String, args: Map<String, JsonElement>): String =
    args.entries.joinToString(", ") { (key, value) ->
        if (tool == "type_text" && key == "text") {
            val length = (value as? JsonPrimitive)?.content?.length ?: value.toString().length
            "text=<$length chars>"
        } else {
            "$key=${value.toString().take(80)}"
        }
    }
