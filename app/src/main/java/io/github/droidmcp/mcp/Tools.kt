package io.github.droidmcp.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** An expected tool failure. Reported to the model as a result with isError = true. */
open class ToolError(message: String) : Exception(message)

/** The client cancelled the call, e.g. while a confirmation prompt was pending. */
class ToolCancelledException : ToolError("Request cancelled")

/** A gesture was submitted but Android's result callback did not arrive before the timeout. */
class GestureTimeoutException(message: String) : ToolError(message)

class ToolResult(val content: List<Content>, val isError: Boolean = false) {
    sealed interface Content
    data class Text(val text: String) : Content
    data class Image(val base64: String, val mimeType: String) : Content

    companion object {
        fun text(s: String) = ToolResult(listOf(Text(s)))
        fun error(s: String) = ToolResult(listOf(Text(s)), isError = true)
    }
}

class ToolDef(
    val name: String,
    val title: String,
    val description: String,
    val inputSchema: JsonObject,
    val readOnly: Boolean = false,
    val destructive: Boolean = false,
    /** Always asks the user on the device before running (when confirmations are on). */
    val sensitive: Boolean = false,
    val handler: suspend (ToolCall) -> ToolResult,
)

/** Typed access to tool arguments; type mismatches become a [ToolError]. */
class ToolCall(val name: String, val args: JsonObject, val clientKey: String? = null) {
    /** Set when the client cancels the request or ends its session while the call is active. */
    @Volatile var isCancelled: Boolean = false
        private set

    private val cancelLock = Any()

    internal fun cancel() { synchronized(cancelLock) { isCancelled = true } }

    /**
     * Runs [block] under the cancellation lock unless the call is already cancelled, so a
     * concurrent [cancel] either happens before [block] (returns null) or after it has run.
     * [block] must not suspend: only the gesture submission goes inside.
     */
    internal fun <T> ifActive(block: () -> T): T? = synchronized(cancelLock) {
        if (isCancelled) null else block()
    }

    private fun prim(key: String): JsonPrimitive? {
        val v = args[key] ?: return null
        if (v is JsonNull) return null
        return v as? JsonPrimitive ?: throw ToolError("Argument '$key' must be a scalar value")
    }

    fun string(key: String): String? = prim(key)?.let {
        if (it.isString) it.content else throw ToolError("Argument '$key' must be a string")
    }?.takeIf { it.isNotEmpty() }

    /** Like [string] but keeps empty strings. */
    fun rawString(key: String): String? = prim(key)?.let {
        if (it.isString) it.content else throw ToolError("Argument '$key' must be a string")
    }

    fun int(key: String): Int? = prim(key)?.let {
        it.doubleOrNull?.toInt() ?: it.content.toIntOrNull()
            ?: throw ToolError("Argument '$key' must be a number")
    }

    fun bool(key: String): Boolean? = prim(key)?.let {
        it.booleanOrNull ?: throw ToolError("Argument '$key' must be true or false")
    }

    fun requireString(key: String) = string(key) ?: throw ToolError("Missing required argument '$key'")
    fun requireInt(key: String) = int(key) ?: throw ToolError("Missing required argument '$key'")
}

/** Tiny JSON-Schema builder for tool input schemas. */
object Schema {
    class Prop internal constructor(internal val json: JsonObject)

    fun str(description: String, enum: List<String>? = null) = Prop(buildJsonObject {
        put("type", "string"); put("description", description)
        if (enum != null) put("enum", JsonArray(enum.map(::JsonPrimitive)))
    })

    fun int(description: String) = Prop(buildJsonObject { put("type", "integer"); put("description", description) })
    fun bool(description: String) = Prop(buildJsonObject { put("type", "boolean"); put("description", description) })

    fun obj(vararg props: Pair<String, Prop>, required: List<String> = emptyList()) = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, p) -> put(k, p.json) } }
        if (required.isNotEmpty()) put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
        put("additionalProperties", false)
    }
}
