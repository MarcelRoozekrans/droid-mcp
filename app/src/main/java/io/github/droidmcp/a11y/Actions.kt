package io.github.droidmcp.a11y

import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import io.github.droidmcp.mcp.ToolCall
import io.github.droidmcp.mcp.ToolError
import io.github.droidmcp.shizuku.ShizukuShell

/** Input primitives: node actions first (robust to layout), gestures as fallback. */
object Actions {

    suspend fun click(svc: PilotService, node: AccessibilityNodeInfo, long: Boolean = false): String {
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        var cur: AccessibilityNodeInfo? = node
        var hops = 0
        while (cur != null && hops <= 4) {
            val can = if (long) cur.isLongClickable else cur.isClickable
            if (can && cur.isEnabled && cur.performAction(action)) {
                return if (hops == 0) "node action" else "node action on parent"
            }
            cur = cur.parent
            hops++
        }
        val b = bounds(node)
        if (!tapAt(svc, b.centerX(), b.centerY(), if (long) 800 else 60)) throw ToolError("Gesture was cancelled")
        return "gesture at ${b.centerX()},${b.centerY()}"
    }

    suspend fun tapAt(svc: PilotService, x: Int, y: Int, durationMs: Long = 60, call: ToolCall? = null): Boolean {
        checkOnScreen(svc, x, y)
        val p = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        return svc.gesture(
            GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, durationMs)).build(),
            call,
        )
    }

    suspend fun swipe(svc: PilotService, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
        checkOnScreen(svc, x1, y1); checkOnScreen(svc, x2, y2)
        val p = Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }
        return svc.gesture(
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(p, 0, durationMs.coerceIn(50, 5000)))
                .build(),
        )
    }

    /** Sets text in an input. Returns how it was done. */
    suspend fun typeText(
        svc: PilotService,
        target: AccessibilityNodeInfo?,
        text: String,
        append: Boolean,
        submit: Boolean,
        shellFallback: Boolean,
    ): String {
        val node = target ?: svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: throw ToolError("No input field is focused. Pass the ref of an Input from get_screen.")
        val field = if (node.isEditable) node else findEditable(node)
            ?: throw ToolError("That element is not a text input.")

        if (!field.isFocused) {
            field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (!field.isFocused) field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        val existing = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
        val value = if (append) existing + text else text
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        var how = "set text"
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            if (!ShizukuShell.isReady()) {
                throw ToolError("This field rejected text input. Enabling Shizuku gives a keyboard-level fallback.")
            }
            if (!shellFallback) {
                throw ToolError("This field rejected text input. The shell tool is off, so the Shizuku fallback is unavailable.")
            }
            field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (!append && existing.isNotEmpty()) {
                // Move to end, then one DEL (keycode 67) per existing character.
                val dels = List(existing.length.coerceAtMost(500)) { "67" }.joinToString(" ")
                ShizukuShell.exec("input keyevent KEYCODE_MOVE_END && input keyevent $dels", 10_000)
            }
            ShizukuShell.exec("input text ${shellInputText(text)}", 10_000)
            how = "shell input text"
        }
        if (submit) how += if (submitIme(field, shellFallback)) " + submit" else " (submit failed)"
        return how
    }

    suspend fun submitIme(field: AccessibilityNodeInfo?, shellFallback: Boolean): Boolean {
        val f = field ?: PilotService.instance?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (f != null && f.performAction(AccessibilityAction.ACTION_IME_ENTER.id)) return true
        if (shellFallback && ShizukuShell.isReady()) {
            ShizukuShell.exec("input keyevent KEYCODE_ENTER", 3000)
            return true
        }
        return false
    }

    /** Scrolls so that more content in [direction] becomes visible. */
    suspend fun scroll(svc: PilotService, target: AccessibilityNodeInfo?, direction: String): String {
        val node = target?.let { scrollableAncestor(it) } ?: largestScrollable(svc)
        if (node != null) {
            val directional = when (direction) {
                "down" -> AccessibilityAction.ACTION_SCROLL_DOWN
                "up" -> AccessibilityAction.ACTION_SCROLL_UP
                "left" -> AccessibilityAction.ACTION_SCROLL_LEFT
                else -> AccessibilityAction.ACTION_SCROLL_RIGHT
            }
            if (node.actionList.any { it.id == directional.id } && node.performAction(directional.id)) return "scroll action"
            val generic = if (direction == "down" || direction == "right") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (node.performAction(generic)) return "scroll action"
        }
        // Gesture fallback: swipe against the scroll direction within the container (or screen).
        val area = node?.let { bounds(it) } ?: svc.screenSize().let { Rect(0, it.y / 6, it.x, it.y * 5 / 6) }
        val cx = area.centerX(); val cy = area.centerY()
        val dx = area.width() * 3 / 10; val dy = area.height() * 3 / 10
        val ok = when (direction) {
            "down" -> swipe(svc, cx, cy + dy, cx, cy - dy, 350)
            "up" -> swipe(svc, cx, cy - dy, cx, cy + dy, 350)
            "left" -> swipe(svc, cx - dx, cy, cx + dx, cy, 350)
            else -> swipe(svc, cx + dx, cy, cx - dx, cy, 350)
        }
        if (!ok) throw ToolError("Scroll gesture was cancelled")
        return "swipe gesture"
    }

    // -----------------------------------------------------------------------------------------

    fun bounds(n: AccessibilityNodeInfo) = Rect().also { n.getBoundsInScreen(it) }

    private fun checkOnScreen(svc: PilotService, x: Int, y: Int) {
        val s = svc.screenSize()
        if (x < 0 || y < 0 || x >= s.x || y >= s.y) throw ToolError("Point $x,$y is outside the ${s.x}x${s.y} screen")
    }

    private fun findEditable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (n.isEditable) return n
        for (i in 0 until n.childCount) n.getChild(i)?.let { c -> findEditable(c)?.let { return it } }
        return null
    }

    private fun scrollableAncestor(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = n
        while (cur != null) { if (cur.isScrollable) return cur; cur = cur.parent }
        return null
    }

    private fun largestScrollable(svc: PilotService): AccessibilityNodeInfo? {
        val root = svc.rootInActiveWindow ?: return null
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0L
        fun visit(n: AccessibilityNodeInfo, level: Int) {
            if (level > 60 || !n.isVisibleToUser) return
            if (n.isScrollable) {
                val b = bounds(n); val a = b.width().toLong() * b.height()
                if (a > bestArea) { best = n; bestArea = a }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, level + 1) }
        }
        visit(root, 0)
        return best
    }

    /** Escapes text for `input text`: shell-quoted, spaces as %s. ASCII only (an `input` limitation). */
    fun shellInputText(text: String): String {
        if (text.any { it.code > 127 }) throw ToolError("Fallback typing only supports ASCII text")
        val s = text.replace("%", "\\%").replace(" ", "%s")
        return "'" + s.replace("'", "'\\''") + "'"
    }
}
