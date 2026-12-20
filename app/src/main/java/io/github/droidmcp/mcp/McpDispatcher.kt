package io.github.droidmcp.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.math.BigInteger

/** Normalizes a JSON-RPC request id for session admission and cancellation lookup: numerically
 * equivalent numbers (`1`, `1.0`, `1e0`) share a key, while string ids stay distinct from numbers. */
internal fun requestIdKey(id: JsonElement): String {
    if (id !is JsonPrimitive) return "j:" + id.toString()
    if (id.isString) return "s:" + id.content
    val raw = id.content
    return canonicalNumberKey(raw) ?: ("r:" + raw)
}

/** Canonical decimal normalization: returns "n:0" for zero, else
 * "n:<sign><digits>E<adjusted exponent>" with leading and trailing zeros stripped. Linear in the
 * literal length; the exponent uses BigInteger so Long.MIN_VALUE and larger magnitudes normalize
 * exactly. Malformed values return null so the caller falls back to the raw literal. */
private fun canonicalNumberKey(raw: String): String? {
    var i = 0
    val n = raw.length
    if (n == 0) return null
    var negative = false
    if (raw[i] == '-' || raw[i] == '+') {
        negative = raw[i] == '-'
        i++
    }
    val digits = StringBuilder(n)
    var fractionDigits = 0L
    var inFraction = false
    var sawDigit = false
    while (i < n) {
        val c = raw[i]
        when {
            c in '0'..'9' -> {
                digits.append(c)
                sawDigit = true
                if (inFraction) fractionDigits++
            }
            c == '.' && !inFraction -> inFraction = true
            c == 'e' || c == 'E' -> break
            else -> return null
        }
        i++
    }
    if (!sawDigit) return null

    var expNegative = false
    val expDigits = StringBuilder()
    if (i < n) {
        i++ // skip e/E
        if (i >= n) return null
        if (raw[i] == '+' || raw[i] == '-') {
            expNegative = raw[i] == '-'
            i++
        }
        if (i >= n) return null
        while (i < n) {
            val c = raw[i]
            if (c !in '0'..'9') return null
            expDigits.append(c)
            i++
        }
    }

    // Zero is zero regardless of exponent magnitude; validate the whole literal above first.
    var start = 0
    while (start < digits.length && digits[start] == '0') start++
    if (start == digits.length) return "n:0"
    var end = digits.length
    while (end > start && digits[end - 1] == '0') end--
    val trailingZeros = (digits.length - end).toLong()
    val exponent = if (expDigits.isEmpty()) {
        BigInteger.ZERO
    } else {
        BigInteger(expDigits.toString()).let { if (expNegative) it.negate() else it }
    }
    // Combine the fraction and trailing-zero shifts before touching the exponent, so no
    // intermediate overflow occurs at the Long boundary.
    val adjusted = exponent.add(BigInteger.valueOf(trailingZeros - fractionDigits))
    return buildString(end - start + 28) {
        append("n:")
        if (negative) append('-')
        append(digits, start, end)
        append('E')
        append(adjusted)
    }
}

/** Hooks for policy (confirmation, audit) around every tool call. */
interface ToolGate {
    /** Return a denial reason to block the call, or null to allow it. */
    suspend fun authorize(tool: ToolDef, call: ToolCall): String? = null
    fun completed(tool: ToolDef, call: ToolCall, result: ToolResult, millis: Long) {}

    object AllowAll : ToolGate
}

/**
 * Transport-independent MCP server core: JSON-RPC 2.0 in, JSON-RPC 2.0 out.
 * Only the "tools" capability is offered.
 *
 * Tool calls run one at a time (a global mutex). That keeps phone input sane and means
 * nothing else can act on the screen while the user is answering a confirmation prompt.
 * A client with an MCP session can cancel an active or queued call with `notifications/cancelled`,
 * or cancel every call of its session with `DELETE /mcp`; handlers see [ToolCall.isCancelled]
 * between steps. Sessionless calls have no cancellation identity and cannot be cancelled.
 */
class McpDispatcher(
    private val serverName: String,
    private val serverVersion: String,
    private val instructions: String,
    private val tools: () -> List<ToolDef>,
    private val gate: ToolGate = ToolGate.AllowAll,
) {
    private val callLock = Mutex()

    companion object {
        val SUPPORTED_VERSIONS = listOf("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")
        const val PARSE_ERROR = -32700
        const val INVALID_REQUEST = -32600
        const val METHOD_NOT_FOUND = -32601
        const val INVALID_PARAMS = -32602
        const val INTERNAL_ERROR = -32603

        fun error(id: JsonElement?, code: Int, message: String) = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id ?: JsonNull)
            putJsonObject("error") { put("code", code); put("message", message) }
        }
    }

    fun isInitialize(msg: JsonElement): Boolean =
        msg is JsonObject && (msg["method"] as? JsonPrimitive)?.contentOrNull == "initialize"

    /** Handles one message. Returns null for notifications and client responses. */
    suspend fun handle(msg: JsonElement, session: SessionState? = null, preAdmitted: ToolCall? = null): JsonObject? {
        if (msg !is JsonObject) return error(null, INVALID_REQUEST, "Invalid Request")
        val id = msg["id"]
        val method = (msg["method"] as? JsonPrimitive)?.contentOrNull
            ?: return if (msg.containsKey("result") || msg.containsKey("error")) null
            else error(id, INVALID_REQUEST, "Missing method")
        val params = msg["params"] as? JsonObject ?: JsonObject(emptyMap())
        if (id == null) {
            // notifications/initialized, cancelled, ... get no reply; a cancellation is applied
            // immediately, without taking the call lock of the call it cancels. Without a session
            // there is no shared identity to cancel by, so a sessionless notification is ignored.
            applyCancellation(msg, method, params, session)
            return null
        }

        return try {
            when (method) {
                "initialize" -> result(id, initialize(params))
                "ping" -> result(id, JsonObject(emptyMap()))
                "tools/list" -> result(id, listTools())
                "tools/call" -> callTool(id, params, session, preAdmitted)
                "resources/list" -> result(id, buildJsonObject { putJsonArray("resources") {} })
                "resources/templates/list" -> result(id, buildJsonObject { putJsonArray("resourceTemplates") {} })
                "prompts/list" -> result(id, buildJsonObject { putJsonArray("prompts") {} })
                else -> error(id, METHOD_NOT_FOUND, "Method not found: $method")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error(id, INTERNAL_ERROR, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun result(id: JsonElement, result: JsonObject) = buildJsonObject {
        put("jsonrpc", "2.0"); put("id", id); put("result", result)
    }

    private fun initialize(params: JsonObject): JsonObject {
        val requested = (params["protocolVersion"] as? JsonPrimitive)?.contentOrNull
        val version = if (requested in SUPPORTED_VERSIONS) requested!! else SUPPORTED_VERSIONS.first()
        return buildJsonObject {
            put("protocolVersion", version)
            putJsonObject("capabilities") { putJsonObject("tools") { put("listChanged", false) } }
            putJsonObject("serverInfo") {
                put("name", serverName); put("title", "Droid MCP"); put("version", serverVersion)
            }
            put("instructions", instructions)
        }
    }

    private fun listTools() = buildJsonObject {
        putJsonArray("tools") {
            tools().forEach { t ->
                addJsonObject {
                    put("name", t.name)
                    put("title", t.title)
                    put("description", t.description)
                    put("inputSchema", t.inputSchema)
                    putJsonObject("annotations") {
                        put("title", t.title)
                        put("readOnlyHint", t.readOnly)
                        put("destructiveHint", t.destructive)
                        put("openWorldHint", false)
                    }
                }
            }
        }
    }

    private fun isJsonRpc20(msg: JsonObject): Boolean {
        val version = msg["jsonrpc"] as? JsonPrimitive ?: return false
        return version.isString && version.content == "2.0"
    }

    private fun applyCancellation(msg: JsonObject, method: String?, params: JsonObject, session: SessionState?) {
        if (method != "notifications/cancelled" || !isJsonRpc20(msg)) return
        val requestId = params["requestId"] ?: return
        session?.cancelRequest(requestIdKey(requestId))
    }

    private suspend fun callTool(
        id: JsonElement, params: JsonObject, session: SessionState?, preAdmitted: ToolCall? = null,
    ): JsonObject {
        val name = params["name"]?.jsonPrimitive?.contentOrNull
            ?: return error(id, INVALID_PARAMS, "Missing tool name")
        val tool = tools().firstOrNull { it.name == name }
            ?: return error(id, INVALID_PARAMS, "Unknown tool: $name")
        val args = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
        val call = preAdmitted ?: ToolCall(name, args, session?.key)
        val requestId = requestIdKey(id)
        if (preAdmitted == null && session != null) {
            when (session.admit(requestId, call)) {
                SessionState.Admission.Duplicate -> return error(id, INVALID_REQUEST, "Duplicate request id in flight")
                SessionState.Admission.Closed ->
                    return result(id, ToolResult.error("Request cancelled: the session was deleted").toJson())
                SessionState.Admission.Accepted -> Unit
            }
        }
        try {
            val res = callLock.withLock {
                val started = System.nanoTime()
                val r = try {
                    if (call.isCancelled) ToolResult.error("Request cancelled before it started")
                    else gate.authorize(tool, call)?.let { ToolResult.error(it) } ?: tool.handler(call)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ToolError) {
                    ToolResult.error(e.message ?: "Tool failed")
                } catch (e: Exception) {
                    ToolResult.error("Internal error in $name: ${e.javaClass.simpleName}: ${e.message}")
                }
                gate.completed(tool, call, r, (System.nanoTime() - started) / 1_000_000)
                r
            }
            return result(id, res.toJson())
        } finally {
            if (session != null) session.release(requestId, call)
        }
    }

    /** Processes a POST body: a single message or (pre-2025-06-18) a batch. */
    suspend fun handleBody(body: JsonElement, session: SessionState? = null): JsonElement? = when (body) {
        is JsonArray -> if (body.isEmpty()) error(null, INVALID_REQUEST, "Empty batch") else handleBatch(body, session)
        else -> handle(body, session)
    }

    private suspend fun handleBatch(body: JsonArray, session: SessionState?): JsonElement? {
        // Admit tool calls and apply cancellation notifications in the batch's own order, before
        // any member waits on the call lock. That way a cancel after its tool call in the same body
        // stops it before it starts, a cancel before its call is a no-op, and a cancel from another
        // request still reaches queued members. Malformed members are skipped here so their normal
        // handler reports the per-member error, and the whole phase is inside the cleanup scope.
        val preAdmitted = arrayOfNulls<ToolCall>(body.size)
        val preKeys = arrayOfNulls<String>(body.size)
        val preResponses = arrayOfNulls<JsonObject>(body.size)
        try {
            for ((i, element) in body.withIndex()) {
                val msg = element as? JsonObject ?: continue
                val id = msg["id"]
                if (id == null) {
                    val method = (msg["method"] as? JsonPrimitive)?.contentOrNull
                    val params = msg["params"] as? JsonObject ?: JsonObject(emptyMap())
                    applyCancellation(msg, method, params, session)
                    continue
                }
                if (session == null) continue
                if ((msg["method"] as? JsonPrimitive)?.contentOrNull != "tools/call") continue
                try {
                    val params = msg["params"] as? JsonObject ?: continue
                    val name = params["name"]?.jsonPrimitive?.contentOrNull ?: continue
                    if (tools().none { it.name == name }) continue
                    val args = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
                    val call = ToolCall(name, args, session.key)
                    val key = requestIdKey(id)
                    when (session.admit(key, call)) {
                        SessionState.Admission.Accepted -> {
                            preAdmitted[i] = call
                            preKeys[i] = key
                        }
                        SessionState.Admission.Duplicate ->
                            preResponses[i] = error(id, INVALID_REQUEST, "Duplicate request id in flight")
                        SessionState.Admission.Closed ->
                            preResponses[i] = result(id, ToolResult.error("Request cancelled: the session was deleted").toJson())
                    }
                } catch (e: Exception) {
                    // Malformed member: handle(element) below returns its own error response.
                }
            }
            val answers = ArrayList<JsonObject>(body.size)
            for ((i, element) in body.withIndex()) {
                // Pass 1 already applied id-less messages carrying a method; handle() would apply them again.
                if (element is JsonObject && element["id"] == null &&
                    (element["method"] as? JsonPrimitive)?.contentOrNull != null) continue
                preResponses[i]?.let {
                    answers += it
                    continue
                }
                val admitted = preAdmitted[i]
                val response = if (admitted != null) handle(element, session, admitted) else handle(element, session)
                if (response != null) answers += response
            }
            return answers.takeIf { it.isNotEmpty() }?.let(::JsonArray)
        } finally {
            if (session != null) {
                for (i in body.indices) {
                    val call = preAdmitted[i] ?: continue
                    session.release(preKeys[i]!!, call)
                }
            }
        }
    }
}

fun ToolResult.toJson() = buildJsonObject {
    putJsonArray("content") {
        content.forEach { c ->
            addJsonObject {
                when (c) {
                    is ToolResult.Text -> { put("type", "text"); put("text", c.text) }
                    is ToolResult.Image -> { put("type", "image"); put("data", c.base64); put("mimeType", c.mimeType) }
                }
            }
        }
    }
    put("isError", isError)
}
