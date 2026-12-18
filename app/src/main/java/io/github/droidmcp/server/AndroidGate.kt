package io.github.droidmcp.server

import io.github.droidmcp.App
import io.github.droidmcp.mcp.ToolCall
import io.github.droidmcp.mcp.ToolDef
import io.github.droidmcp.mcp.ToolError
import io.github.droidmcp.mcp.ToolGate
import io.github.droidmcp.mcp.ToolResult

/** Policy for every tool call: confirmation for sensitive tools + audit logging. */
class AndroidGate(private val app: App) : ToolGate {

    override suspend fun authorize(tool: ToolDef, call: ToolCall): String? {
        if (tool.sensitive && app.prefs.confirmSensitive) {
            val detail = call.args.entries.joinToString("\n") { (k, v) -> "$k: ${v.toString().take(300)}" }
            if (!app.confirm.request("Allow ${tool.title}?", detail.ifBlank { tool.name })) {
                return DENIED
            }
        }
        return null
    }

    override fun completed(tool: ToolDef, call: ToolCall, result: ToolResult, millis: Long) {
        val args = call.args.entries.joinToString(", ") { (k, v) ->
            // Typed text may be private: log its length, not its content.
            if (tool.name == "type_text" && k == "text") "text=<${v.toString().length - 2} chars>"
            else "$k=${v.toString().take(80)}"
        }
        val status = if (result.isError) "ERROR" else "ok"
        app.audit.add("${tool.name}($args) → $status ${millis}ms")
    }

    companion object {
        const val DENIED = "The phone's owner denied this action on the device. Do not retry it unless they ask you to."
    }
}

/** Per-target confirmation for taps on elements like "Send" or "Betalen". */
class Guard(private val app: App) {
    suspend fun confirmIfSensitive(action: String, label: String?, where: String?) {
        if (!app.prefs.confirmSensitive || label.isNullOrBlank()) return
        if (!app.prefs.sensitiveRegex().containsMatchIn(label)) return
        val ok = app.confirm.request(
            "Allow: $action “${label.take(60)}”?",
            "Requested by the MCP client${where?.let { " in $it" } ?: ""}.",
        )
        if (!ok) throw ToolError(AndroidGate.DENIED)
    }

    suspend fun confirm(title: String, detail: String) {
        if (!app.prefs.confirmSensitive) return
        if (!app.confirm.request(title, detail)) throw ToolError(AndroidGate.DENIED)
    }
}
