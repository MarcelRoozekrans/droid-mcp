package io.github.droidmcp.server

import io.github.droidmcp.App
import io.github.droidmcp.mcp.ToolCall
import io.github.droidmcp.mcp.ToolCancelledException
import io.github.droidmcp.mcp.ToolDef
import io.github.droidmcp.mcp.ToolError
import io.github.droidmcp.mcp.ToolGate
import io.github.droidmcp.mcp.ToolResult

/** Policy for every tool call: confirmation for sensitive tools + audit logging. */
class AndroidGate(private val app: App) : ToolGate {

    override suspend fun authorize(tool: ToolDef, call: ToolCall): String? {
        if (tool.sensitive && app.prefs.confirmSensitive) {
            val detail = call.args.entries.joinToString("\n") { (k, v) -> "$k: ${v.toString().take(300)}" }
            if (!app.confirm.request("Allow ${tool.title}?", detail.ifBlank { tool.name }, call = call)) {
                if (call.isCancelled) throw ToolCancelledException()
                return DENIED
            }
        }
        return null
    }

    override fun completed(tool: ToolDef, call: ToolCall, result: ToolResult, millis: Long) {
        val args = auditArgs(tool.name, call.args)
        val status = if (result.isError) "ERROR" else "ok"
        app.audit.add("${tool.name}($args) → $status ${millis}ms")
    }

    companion object {
        const val DENIED = "The phone's owner denied this action on the device. Do not retry it unless they ask you to."
    }
}

/** Per-target confirmation for taps on elements like "Send" or "Betalen". */
class Guard(private val app: App) {
    /** Returns normally when allowed or not needed; throws [ToolCancelledException] if [call] was
     * cancelled while asking, and the denial [ToolError] when the owner refused. */
    suspend fun confirmIfSensitive(action: String, label: String?, where: String?, call: ToolCall? = null) {
        val prefs = app.prefs
        val target = label?.takeIf { it.isNotBlank() } ?: return
        if (!prefs.confirmSensitive || !isSensitiveLabel(target, prefs.sensitiveRegex())) return
        val ok = app.confirm.request(
            "Allow: $action “${target.take(60)}”?",
            "Requested by the MCP client${where?.let { " in $it" } ?: ""}.",
            call = call,
        )
        if (!ok) {
            if (call?.isCancelled == true) throw ToolCancelledException()
            throw ToolError(AndroidGate.DENIED)
        }
    }

    suspend fun confirm(title: String, detail: String, call: ToolCall? = null) {
        if (!app.prefs.confirmSensitive) return
        val ok = app.confirm.request(title, detail, call = call)
        if (!ok) {
            if (call?.isCancelled == true) throw ToolCancelledException()
            throw ToolError(AndroidGate.DENIED)
        }
    }
}

/** True when [label] names an action with real-world consequences. */
internal fun isSensitiveLabel(label: String?, regex: Regex): Boolean =
    !label.isNullOrBlank() && regex.containsMatchIn(label)
