package io.github.droidmcp.a11y

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.github.droidmcp.mcp.ToolError
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Turns the accessibility tree into a compact, model-friendly element list:
 *
 *   [e12] Button "Send" #send {tap} @980,2210
 *
 * Refs are unique across snapshots (e1, e2, … keep counting), so a ref from an older
 * snapshot is reported as stale instead of silently hitting a different element.
 */
object Screen {
    class Element(val ref: String, val node: AccessibilityNodeInfo, val bounds: Rect, val label: String, val interactive: Boolean)
    class Snapshot internal constructor(
        val text: String,
        val elements: List<Element>,
        internal val refs: Map<String, AccessibilityNodeInfo>,
    )

    private val refs = ConcurrentHashMap<String, AccessibilityNodeInfo>()
    private val counter = AtomicInteger(0)

    private fun nextRef(): String {
        if (counter.get() > 99_000) counter.set(0)
        return "e" + counter.incrementAndGet()
    }

    /** Builds a snapshot and publishes its refs immediately. */
    @Synchronized
    fun snapshot(svc: PilotService, filter: String? = null, maxElements: Int = 200, includeSystem: Boolean = false): Snapshot {
        val snap = buildSnapshot(svc, filter, maxElements, includeSystem)
        publish(snap)
        return snap
    }

    /**
     * Builds a snapshot without touching the published refs. Callers that may discard the result
     * (screenshot's unchanged branch) use this and call [publish] only when returning the refs.
     */
    fun buildSnapshot(svc: PilotService, filter: String? = null, maxElements: Int = 200, includeSystem: Boolean = false): Snapshot {
        val localRefs = HashMap<String, AccessibilityNodeInfo>()
        val size = svc.screenSize()
        val screenArea = size.x.toLong() * size.y
        val windows = runCatching { svc.windows }.getOrDefault(emptyList()).sortedByDescending { it.layer }
        val keyboard = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val orientation = if (size.x > size.y) "landscape" else "portrait"

        val out = StringBuilder()
        val elements = ArrayList<Element>()
        var truncated = 0
        val pkg = svc.foregroundPackage()
        out.append("app: ").append(pkg ?: "unknown")
        svc.lastActivity?.takeIf { pkg != null && pkg == svc.lastPackage }
            ?.let { out.append(" (").append(it.substringAfterLast('.')).append(')') }
        out.append(" | screen ${size.x}x${size.y} $orientation | keyboard: ${if (keyboard) "visible" else "hidden"}\n")

        val f = filter?.lowercase()

        fun emit(n: AccessibilityNodeInfo, label: String, interactive: Boolean, depth: Int): Boolean {
            val b = Rect().also { n.getBoundsInScreen(it) }
            if (b.width() <= 0 || b.height() <= 0) return false
            val id = n.viewIdResourceName?.substringAfter(":id/")
            if (f != null && !label.lowercase().contains(f) && id?.lowercase()?.contains(f) != true) return false
            if (elements.size >= maxElements) { truncated++; return false }
            val ref = nextRef()
            localRefs[ref] = n
            elements += Element(ref, n, b, label, interactive)
            out.append(if (f == null) "  ".repeat(depth) else "").append(describe(ref, n, label, id, b)).append('\n')
            return true
        }

        fun walk(n: AccessibilityNodeInfo, depth: Int, insideLabeled: Boolean, level: Int) {
            if (level > 80 || !n.isVisibleToUser) return
            val interactive = n.isClickable || n.isLongClickable || n.isEditable || n.isScrollable || n.isCheckable
            var label = ownLabel(n)
            var childrenInside = insideLabeled
            var emitted = false
            if (interactive) {
                if (label.isBlank() && (n.isClickable || n.isLongClickable)) {
                    label = descendantText(n)
                    childrenInside = label.isNotBlank()
                }
                emitted = emit(n, label, true, depth)
            } else if (label.isNotBlank() && !insideLabeled) {
                emitted = emit(n, label, false, depth)
            }
            val childDepth = if (emitted) depth + 1 else depth
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, childDepth, childrenInside, level + 1) }
        }

        for (w in windows) {
            when (w.type) {
                AccessibilityWindowInfo.TYPE_INPUT_METHOD,
                AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY,
                AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER,
                AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY -> continue
            }
            val r = Rect().also { w.getBoundsInScreen(it) }
            val small = r.width().toLong() * r.height() < screenArea * 0.06
            if (w.type == AccessibilityWindowInfo.TYPE_SYSTEM && small && !w.isActive && !includeSystem) continue
            val root = w.root ?: continue
            out.append("\n# ").append(windowType(w.type)).append(" window: ").append(root.packageName ?: "?")
            w.title?.let { out.append(" \"").append(trunc(it.toString(), 40)).append('"') }
            if (w.isActive) out.append(" (active)")
            out.append('\n')
            walk(root, 0, false, 0)
        }

        if (elements.isEmpty()) {
            out.append(
                if (f != null) "\nNo elements match \"$filter\".\n"
                else "\nNo readable elements. The screen may be off or locked, or the app draws its own UI " +
                    "(game, map, video). Try screenshot.\n",
            )
        }
        if (truncated > 0) out.append("… $truncated more elements not shown (use filter or max_elements)\n")
        return Snapshot(out.toString(), elements, localRefs)
    }

    /** Publishes the refs of a snapshot built with [buildSnapshot], replacing earlier refs. */
    @Synchronized
    internal fun publish(snapshot: Snapshot) {
        refs.clear()
        refs.putAll(snapshot.refs)
    }

    /** Resolves a ref from the latest snapshot, verifying the element still exists. */
    fun resolve(ref: String): AccessibilityNodeInfo {
        val key = ref.trim().removePrefix("[").removeSuffix("]")
        val node = refs[key] ?: throw ToolError("Unknown or stale ref '$ref'. Call get_screen to get current refs.")
        if (!node.refresh() || !node.isVisibleToUser) {
            throw ToolError("Element $ref is no longer on screen. Call get_screen again.")
        }
        return node
    }

    fun labelOf(n: AccessibilityNodeInfo): String = ownLabel(n).ifBlank { descendantText(n) }

    /** Deepest visible node containing the point, in the top-most window that contains it. */
    fun nodeAt(svc: PilotService, x: Int, y: Int): AccessibilityNodeInfo? {
        val windows = runCatching { svc.windows }.getOrDefault(emptyList()).sortedByDescending { it.layer }
        for (w in windows) {
            val r = Rect().also { w.getBoundsInScreen(it) }
            if (!r.contains(x, y)) continue
            val root = w.root ?: continue
            var cur: AccessibilityNodeInfo = root
            while (true) {
                val next = (0 until cur.childCount).asSequence().mapNotNull { cur.getChild(it) }.lastOrNull {
                    it.isVisibleToUser && Rect().also { b -> it.getBoundsInScreen(b) }.contains(x, y)
                } ?: break
                cur = next
            }
            return cur
        }
        return null
    }

    /** True if any visible node's text or description contains [text] (case-insensitive). */
    fun containsText(svc: PilotService, text: String): Boolean {
        val windows = runCatching { svc.windows }.getOrDefault(emptyList())
        return windows.any { w ->
            w.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                (w.root?.findAccessibilityNodeInfosByText(text)?.any { it.isVisibleToUser } == true)
        }
    }

    // ---------------------------------------------------------------------------------------

    private fun ownLabel(n: AccessibilityNodeInfo): String {
        val text = if (n.isShowingHintText) null else n.text?.toString()?.trim()
        val desc = n.contentDescription?.toString()?.trim()
        return when {
            !text.isNullOrBlank() -> text
            !desc.isNullOrBlank() -> desc
            else -> ""
        }
    }

    private fun descendantText(n: AccessibilityNodeInfo, max: Int = 100): String {
        val parts = ArrayList<String>()
        var len = 0
        fun visit(c: AccessibilityNodeInfo, level: Int) {
            if (len >= max || level > 12 || !c.isVisibleToUser) return
            val l = ownLabel(c)
            if (l.isNotBlank()) { parts += l; len += l.length }
            for (i in 0 until c.childCount) c.getChild(i)?.let { visit(it, level + 1) }
        }
        for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, 1) }
        return trunc(parts.joinToString(" · "), max)
    }

    private fun describe(ref: String, n: AccessibilityNodeInfo, label: String, id: String?, b: Rect): String {
        val sb = StringBuilder("[").append(ref).append("] ").append(role(n))
        if (label.isNotBlank()) sb.append(" \"").append(trunc(label, 100)).append('"')
        val desc = n.contentDescription?.toString()?.trim()
        if (!desc.isNullOrBlank() && desc != label) sb.append(" desc=\"").append(trunc(desc, 60)).append('"')
        if (n.isEditable) n.hintText?.toString()?.takeIf { it.isNotBlank() }
            ?.let { sb.append(" hint=\"").append(trunc(it, 40)).append('"') }
        if (!id.isNullOrBlank()) sb.append(" #").append(id)

        val flags = ArrayList<String>(4)
        if (n.isClickable) flags += "tap"
        if (n.isLongClickable) flags += "long"
        if (n.isEditable) flags += "edit"
        if (n.isScrollable) flags += "scroll"
        if (n.isCheckable) flags += if (n.isChecked) "checked" else "unchecked"
        if (n.isSelected) flags += "selected"
        if (n.isFocused) flags += "focused"
        if (!n.isEnabled) flags += "disabled"
        if (n.isPassword) flags += "password"
        n.stateDescription?.toString()?.takeIf { it.isNotBlank() }?.let { flags += trunc(it, 20) }
        if (flags.isNotEmpty()) sb.append(" {").append(flags.joinToString(",")).append('}')
        sb.append(" @").append(b.centerX()).append(',').append(b.centerY())
        return sb.toString()
    }

    private fun role(n: AccessibilityNodeInfo): String {
        if (n.isEditable) return "Input"
        val simple = n.className?.toString()?.substringAfterLast('.') ?: "View"
        val r = simple.removePrefix("AppCompat").removePrefix("Material")
        return when {
            r == "TextView" -> if (n.isClickable) "Button" else "Text"
            r == "View" && n.isClickable -> "Button"
            r == "ViewGroup" || r == "FrameLayout" || r == "LinearLayout" || r == "RelativeLayout" ||
                r == "ConstraintLayout" -> if (n.isClickable) "Item" else "Group"
            else -> r
        }
    }

    private fun windowType(t: Int) = when (t) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> "app"
        AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
        else -> "other"
    }

    private fun trunc(s: String, max: Int): String {
        val oneLine = s.replace('\n', ' ').replace('"', '\'')
        return if (oneLine.length <= max) oneLine else oneLine.take(max - 1) + "…"
    }
}
