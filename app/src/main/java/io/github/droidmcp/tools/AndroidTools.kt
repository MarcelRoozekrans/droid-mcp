package io.github.droidmcp.tools

import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.util.Base64
import io.github.droidmcp.App
import io.github.droidmcp.a11y.Actions
import io.github.droidmcp.a11y.NotifListener
import io.github.droidmcp.a11y.PilotService
import io.github.droidmcp.a11y.Screen
import io.github.droidmcp.mcp.GestureTimeoutException
import io.github.droidmcp.mcp.Schema
import io.github.droidmcp.mcp.ToolCall
import io.github.droidmcp.mcp.ToolCancelledException
import io.github.droidmcp.mcp.ToolDef
import io.github.droidmcp.mcp.ToolError
import io.github.droidmcp.mcp.ToolResult
import io.github.droidmcp.server.AndroidGate
import io.github.droidmcp.server.Guard
import io.github.droidmcp.server.Net
import io.github.droidmcp.shizuku.ShizukuShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/** The MCP tool surface. Each tool is small; the heavy lifting lives in a11y/. */
class AndroidTools(private val app: App) {
    private val guard = Guard(app)
    private val pm get() = app.packageManager
    /** Per-session baseline of the previous full screenshot's luma snapshot (bounded LRU). */
    private val screenshotBaselines = LinkedHashMap<String, ScreenSense.FrameSnapshot>()

    private fun appLabel(pkg: String?): String? = pkg?.let {
        runCatching { pm.getApplicationLabel(pm.getApplicationInfo(it, 0)).toString() }.getOrDefault(it)
    }

    private suspend fun settled(svc: PilotService, what: String): ToolResult {
        svc.waitIdle()
        return ToolResult.text("$what. Foreground app: ${svc.foregroundPackage() ?: "unknown"}. Call get_screen to see the result.")
    }

    /** Applies one short tap gesture per point, with the same guard/cancel/timeout accounting as tap_many. */
    private suspend fun runTaps(svc: PilotService, points: List<Pair<Int, Int>>, interval: Long, c: ToolCall) {
        var applied = 0
        for ((i, p) in points.withIndex()) {
            if (c.isCancelled) {
                throw ToolError(tapCancelledMessage(p.first, p.second, applied, points.size))
            }
            // Same sensitive-target check as tap(x,y); re-check each point because earlier taps change the screen.
            Screen.nodeAt(svc, p.first, p.second)?.let { node ->
                try {
                    guard.confirmIfSensitive("tap", Screen.labelOf(node), appLabel(node.packageName?.toString()), c)
                } catch (e: ToolCancelledException) {
                    throw ToolError(tapCancelledMessage(p.first, p.second, applied, points.size))
                } catch (e: ToolError) {
                    throw ToolError(tapDeniedMessage(e.message ?: AndroidGate.DENIED, p.first, p.second, applied, points.size))
                }
            }
            val delivered = try {
                // Submission is ordered against cancel in PilotService.gesture.
                Actions.tapAt(svc, p.first, p.second, call = c)
            } catch (e: ToolCancelledException) {
                throw ToolError(tapCancelledMessage(p.first, p.second, applied, points.size))
            } catch (e: GestureTimeoutException) {
                throw ToolError(tapTimedOutMessage(p.first, p.second, applied, points.size))
            }
            if (!delivered) {
                throw ToolError(
                    "Tap gesture was cancelled at point ${p.first},${p.second} after $applied of ${points.size} taps",
                )
            }
            applied++
            if (i < points.lastIndex && interval > 0) delay(interval)
        }
    }

    /** Raw key injection runs through Shizuku, so it needs the same opt-in as the shell tool. */
    private fun requireShellOptIn(what: String) {
        if (!app.prefs.shellEnabled) {
            throw ToolError("The shell tool is off, so $what is not available. Turn on \"Enable shell tool\" in the Droid MCP app first.")
        }
    }

    private fun notifSummary(sbn: StatusBarNotification): Pair<String, String> {
        val ex = sbn.notification.extras
        val title = ex.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = (ex.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT)
            ?: ex.getCharSequence(android.app.Notification.EXTRA_TEXT))?.toString().orEmpty()
        return title to body
    }

    /** Waits until the screen matches [text] and [pkg], or [timeoutMs] passes. */
    private suspend fun awaitCondition(
        svc: PilotService,
        text: String?,
        pkg: String?,
        gone: Boolean,
        timeoutMs: Long,
        start: Long,
    ): ToolResult {
        while (true) {
            val pkgOk = pkg == null || svc.foregroundPackage() == pkg
            val textOk = text == null || Screen.containsText(svc, text) != gone
            val elapsed = SystemClock.uptimeMillis() - start
            if (pkgOk && textOk) return ToolResult.text("Condition met after ${elapsed}ms")
            if (elapsed >= timeoutMs) {
                return ToolResult.error(
                    "Timed out after ${elapsed}ms. Foreground app: ${svc.foregroundPackage()}. Call get_screen to inspect.",
                )
            }
            withTimeoutOrNull(300) { PilotService.events.first() }
        }
    }

    val list: List<ToolDef> = listOf(
        ToolDef(
            name = "get_screen",
            title = "Read screen",
            description = "List what is on screen as elements with refs, e.g. " +
                "[e12] Button \"Send\" #send {tap} @980,2210 (role, label, view id, flags, center point). " +
                "Use the refs with tap, type_text, long_press and scroll. Call this again after the screen changes.",
            inputSchema = Schema.obj(
                "filter" to Schema.str("Only list elements whose text, description or view id contains this (case-insensitive)"),
                "max_elements" to Schema.int("Maximum number of elements to list (default 200)"),
                "include_system" to Schema.bool("Also include the status bar and navigation bar (default false)"),
            ),
            readOnly = true,
        ) { c ->
            val svc = PilotService.require()
            val snap = Screen.snapshot(svc, c.string("filter"), (c.int("max_elements") ?: 200).coerceIn(10, 1000), c.bool("include_system") ?: false)
            ToolResult.text(snap.text)
        },

        ToolDef(
            name = "screenshot",
            title = "Screenshot",
            description = "Capture the screen as a JPEG. Use it for visual content that the element list can't describe " +
                "(images, maps, games, charts). Use region=\"x,y,w,h\" (device pixels) to crop to the panel or area " +
                "you need before scaling; a cropped image stays sharper at the same max_size and costs fewer tokens. " +
                "Use only_changed=true to crop to the area that changed since this MCP session's previous full " +
                "screenshot, or get text-only {\"changed\":false} when nothing changed. Every image reply " +
                "includes a JSON line with region, image size and scale_x/scale_y (device_x = region_x + " +
                "px / scale_x, device_y = region_y + py / scale_y); a full frame reports region " +
                "\"0,0,screenW,screenH\", so use these ratios rather than assuming a factor across max_size tiers. " +
                "only_changed advances the session baseline; if " +
                "a reply is lost or encoding fails, request a full screenshot (omit only_changed) to restore the " +
                "complete current view. With mark_elements=true, element refs are drawn on the image and the " +
                "matching element list is returned too (a fresh snapshot, so earlier refs become stale).",
            inputSchema = Schema.obj(
                "max_size" to Schema.int("Longest side in pixels of the returned image (default 1024, max 2048); applies after cropping"),
                "quality" to Schema.int("JPEG quality 30-95 (default 70)"),
                "mark_elements" to Schema.bool("Draw interactive element refs onto the screenshot (default false)"),
                "region" to Schema.str("Crop area in device pixels as x,y,w,h before scaling; clamped to the screen and cannot be combined with only_changed"),
                "only_changed" to Schema.bool("Crop to what changed since this MCP session's previous full screenshot (text-only when unchanged); default false"),
            ),
            readOnly = true,
        ) { c ->
            val svc = PilotService.require()
            val marked = c.bool("mark_elements") ?: false
            val onlyChanged = c.bool("only_changed") ?: false
            val regionSpec = c.string("region")
            if (onlyChanged && regionSpec != null) throw ToolError("only_changed cannot be combined with region")
            val maxSize = (c.int("max_size") ?: 1024).coerceIn(256, 2048)
            val quality = (c.int("quality") ?: 70).coerceIn(30, 95)
            val bmp = svc.screenshot()
            // Build element info next to the capture; refs are published only when the image is returned.
            val pendingSnap = if (marked) Screen.buildSnapshot(svc) else null
            val fullW = bmp.width
            val fullH = bmp.height
            val region = regionSpec?.let { parseRegion(it, fullW, fullH) }

            var cropRegion: ImageRegion? = region
            var changedFlag: Boolean? = null
            var changedCells: Int? = null
            var baselineNote: String? = null
            var baselineToStore: ScreenSense.FrameSnapshot? = null
            val baseKey = c.clientKey
            if (region == null) {
                if (baseKey != null) {
                    val pixels = IntArray(fullW * fullH)
                    bmp.getPixels(pixels, 0, fullW, 0, 0, fullW, fullH)
                    val current = withContext(Dispatchers.Default) { ScreenSense.snapshot(pixels, fullW, fullH) }
                    val previous = screenshotBaselines[baseKey]
                    val hadBaseline = previous != null && previous.width == fullW &&
                        previous.height == fullH && previous.scale == current.scale
                    if (onlyChanged) {
                        val diff = if (hadBaseline) {
                            withContext(Dispatchers.Default) { ScreenSense.changedRegion(previous, current) }
                        } else null
                        if (hadBaseline && diff == null) {
                            // Nothing changed: refresh LRU recency, keep the baseline and return no image/refs.
                            touchBaseline(baseKey)
                            return@ToolDef ToolResult.text("{\"changed\":false}")
                        }
                        changedFlag = true
                        if (diff != null) {
                            cropRegion = ImageRegion(diff.x, diff.y, diff.w, diff.h)
                            changedCells = diff.cells
                        } else {
                            cropRegion = ImageRegion(0, 0, fullW, fullH)
                            baselineNote = "first"
                        }
                    }
                    baselineToStore = current
                } else if (onlyChanged) {
                    changedFlag = true
                    baselineNote = "none"
                    cropRegion = ImageRegion(0, 0, fullW, fullH)
                }
            }

            if (pendingSnap != null) drawMarks(bmp, pendingSnap)
            val r = cropRegion
            val source = if (r != null && !(r.x == 0 && r.y == 0 && r.w == fullW && r.h == fullH)) {
                Bitmap.createBitmap(bmp, r.x, r.y, r.w, r.h)
            } else bmp
            val jpeg = withContext(Dispatchers.Default) { encode(source, maxSize, quality) }
            if (source !== bmp) {
                source.recycle()
                bmp.recycle()
            }
            // Advance the baseline and publish refs only after the image encoded successfully.
            if (baseKey != null && baselineToStore != null) storeBaseline(baseKey, baselineToStore)
            if (pendingSnap != null) Screen.publish(pendingSnap)
            val content = mutableListOf<ToolResult.Content>(ToolResult.Image(jpeg, "image/jpeg"))
            val metaRegion = r ?: ImageRegion(0, 0, fullW, fullH)
            val (iw, ih) = scaledSize(metaRegion.w, metaRegion.h, maxSize)
            content += ToolResult.Text(
                screenshotMetadata(metaRegion, iw, ih, changedFlag, changedCells, baselineNote),
            )
            if (pendingSnap != null) content += ToolResult.Text(pendingSnap.text)
            ToolResult(content)
        },

        ToolDef(
            name = "screen_state",
            title = "Screen state as text",
            description = "Compact text summary of the screen without returning an image: yellowBar fraction " +
                "and on/off flag for the bottom order bar of the base HUD, redDots (small saturated-red blob " +
                "candidates) with device x,y and 12x24 grid cell, and a frame hash. Pass the previous reply's " +
                "hash as since_hash to get changed=true/false from an approximate 8x8 dHash comparison; " +
                "changed is null without since_hash, and a tiny change such as a 20x20 red dot between hash " +
                "samples can leave changed=false even when redDots changes. Use it to poll cheaply between " +
                "taps or after tap_many instead of sending screenshots to the model. Note that redDots also " +
                "catches small red game art, so confirm with a screenshot before acting on a dot.",
            inputSchema = Schema.obj(
                "step" to Schema.int("Red-blob scan step in pixels (default 4, range 2-12)"),
                "min_red" to Schema.int("Minimum red samples for a blob (default 4, range 1-50)"),
                "since_hash" to Schema.str("The hash from your previous screen_state call; changed is true when the frame hash differs. Omit on the first call."),
            ),
            readOnly = true,
        ) { c ->
            val svc = PilotService.require()
            val bmp = svc.screenshot()
            val w = bmp.width
            val h = bmp.height
            val pixels = IntArray(w * h)
            val step = c.int("step") ?: 4
            val minRed = c.int("min_red") ?: 4
            val prev = c.string("since_hash")
            val result = withContext(Dispatchers.Default) {
                bmp.getPixels(pixels, 0, w, 0, 0, w, h)
                bmp.recycle()
                ScreenSense.analyze(pixels, w, h, step, minRed, prev)
            }
            ToolResult.text(result.json)
        },

        ToolDef(
            name = "tap",
            title = "Tap",
            description = "Tap an element by ref (preferred) or a screen point (x, y in screen pixels).",
            inputSchema = Schema.obj(
                "ref" to Schema.str("Element ref from get_screen, e.g. e12"),
                "x" to Schema.int("X coordinate (when no ref)"),
                "y" to Schema.int("Y coordinate (when no ref)"),
            ),
        ) { c ->
            val svc = PilotService.require()
            val ref = c.string("ref")
            if (ref != null) {
                val node = Screen.resolve(ref)
                guard.confirmIfSensitive("tap", Screen.labelOf(node), appLabel(node.packageName?.toString()), c)
                val how = Actions.click(svc, node)
                settled(svc, "Tapped $ref ($how)")
            } else {
                val x = c.requireInt("x"); val y = c.requireInt("y")
                Screen.nodeAt(svc, x, y)?.let { guard.confirmIfSensitive("tap", Screen.labelOf(it), appLabel(it.packageName?.toString()), c) }
                if (!Actions.tapAt(svc, x, y)) throw ToolError("Tap gesture was cancelled")
                settled(svc, "Tapped at $x,$y")
            }
        },

        ToolDef(
            name = "tap_many",
            title = "Tap many points",
            description = "Tap several screen points in one call, without per-tap round trips. Use it for " +
                "repeated taps (e.g. 25 taps on one point), double taps (repeat the point twice) or a sequence " +
                "of taps planned from one screenshot. Points are x,y pairs separated by ';' or newlines, " +
                "at most 100; every point is bounds-checked before the first tap. Like tap, each point asks " +
                "the owner for confirmation when the element at that position has a sensitive label. " +
                "Each tap is a short gesture, spaced by interval_ms; wait_ms adds a pause after the last tap. " +
                "Set snapshot_ms to request one JPEG that many ms after the last tap completes (before wait_ms " +
                "and the settle wait) to catch click animations or verify where the tap landed; the reply then " +
                "also has region/image/scale_x/scale_y metadata and both requested and measured timing. The " +
                "snapshot does not change the screenshot only_changed baseline; if it fails after the taps " +
                "completed, the reply still reports the completed taps with a snapshot warning. Returns once " +
                "the screen has settled.",
            inputSchema = Schema.obj(
                "points" to Schema.str("Points as x,y pairs separated by ';' or newlines, e.g. \"380,2428;380,2428\""),
                "interval_ms" to Schema.int("Pause between taps (default 150, range 0-2000)"),
                "wait_ms" to Schema.int("Extra pause after the last tap, before settling (default 0, range 0-5000)"),
                "snapshot_ms" to Schema.int("Requested delay in ms after the last tap before taking one snapshot JPEG to catch click animations (range 0-2000); omit for no image"),
                "snapshot_max_size" to Schema.int("Snapshot longest side in pixels (default 1024, range 256-2048)"),
                "snapshot_quality" to Schema.int("Snapshot JPEG quality 30-95 (default 50)"),
                required = listOf("points"),
            ),
        ) { c ->
            val svc = PilotService.require()
            val points = parsePoints(c.requireString("points"))
            val size = svc.screenSize()
            validatePoints(points, size.x, size.y)
            val interval = (c.int("interval_ms") ?: 150).toLong().coerceIn(0, 2000)
            val waitMs = (c.int("wait_ms") ?: 0).toLong().coerceIn(0, 5000)
            val snapshotMs = c.int("snapshot_ms")?.coerceIn(0, 2000)
            val snapshotMax = (c.int("snapshot_max_size") ?: 1024).coerceIn(256, 2048)
            val snapshotQuality = (c.int("snapshot_quality") ?: 50).coerceIn(30, 95)
            val start = SystemClock.uptimeMillis()
            runTaps(svc, points, interval, c)
            val lastTapAt = SystemClock.uptimeMillis()
            var snapshot: Pair<String, String>? = null
            var snapshotElapsedMs = 0L
            var snapshotWarning: String? = null
            if (snapshotMs != null) {
                // Poll the cancel flag so a cancelled call releases the tool mutex promptly.
                val snapshotAt = lastTapAt + snapshotMs
                while (!c.isCancelled) {
                    val left = snapshotAt - SystemClock.uptimeMillis()
                    if (left <= 0) break
                    delay(minOf(left, 100L))
                }
                if (!c.isCancelled) {
                    try {
                        val bmp = svc.screenshot(c)
                        snapshotElapsedMs = SystemClock.uptimeMillis() - lastTapAt
                        try {
                            // Skip encoding if cancellation arrived during capture.
                            if (!c.isCancelled) {
                                val (iw, ih) = scaledSize(bmp.width, bmp.height, snapshotMax)
                                val jpeg = withContext(Dispatchers.Default) { encode(bmp, snapshotMax, snapshotQuality) }
                                if (!c.isCancelled) {
                                    snapshot = jpeg to screenshotMetadata(ImageRegion(0, 0, bmp.width, bmp.height), iw, ih)
                                }
                            }
                        } finally {
                            bmp.recycle()
                        }
                    } catch (e: ToolCancelledException) {
                        // Client cancelled during capture; the taps already completed, so skip the image.
                    } catch (e: ToolError) {
                        snapshotWarning = e.message ?: "snapshot capture failed"
                    }
                }
            }
            if (waitMs > 0) {
                // Stop waiting for the screen as soon as the client cancels; every tap was already applied.
                val until = SystemClock.uptimeMillis() + waitMs
                while (!c.isCancelled) {
                    val left = until - SystemClock.uptimeMillis()
                    if (left <= 0) break
                    delay(minOf(left, 100L))
                }
            }
            val result = settled(svc, "Tapped ${points.size} point(s) in ${SystemClock.uptimeMillis() - start}ms")
            val summary = result.content.filterIsInstance<ToolResult.Text>().joinToString("\n") { it.text }
            val snap = if (c.isCancelled) null else snapshot
            val warning = snapshotWarning
            when {
                snap != null -> ToolResult(
                    listOf(
                        ToolResult.Text(
                            "$summary Snapshot: requested +${snapshotMs}ms after the last tap; " +
                                "received +${snapshotElapsedMs}ms after it.",
                        ),
                        ToolResult.Image(snap.first, "image/jpeg"),
                        ToolResult.Text(snap.second),
                    ),
                )
                warning != null -> ToolResult.text(
                    "$summary Snapshot failed after all ${points.size} tap(s) completed: $warning. " +
                        "The taps were applied; only the snapshot failed, so do not repeat them.",
                )
                else -> result
            }
        },

        ToolDef(
            name = "tap_area",
            title = "Tap an area center or plus cluster",
            description = "Tap the middle of a device-pixel rectangle, or a 5-point plus cluster inside it. " +
                "Use with a tight screenshot crop around a target (presents, buildings, large icons): pass " +
                "region=\"x,y,w,h\" as the target's solid-body box. pattern=center taps its exact midpoint; " +
                "pattern=plus taps the midpoint plus four points at quarter-width/height offsets, for large " +
                "map objects where the estimate is uncertain. Never use plus on action buttons, tabs, popups " +
                "or small controls. Same sensitive-target confirmation, cancellation and timeout rules as tap_many.",
            inputSchema = Schema.obj(
                "region" to Schema.str("Target box in device pixels as x,y,w,h; clamped to the screen"),
                "pattern" to Schema.str("center (default) or plus", listOf("center", "plus")),
                "interval_ms" to Schema.int("Pause between taps (default 200, range 0-2000)"),
                "wait_ms" to Schema.int("Extra pause after the last tap, before settling (default 600, range 0-5000)"),
                required = listOf("region"),
            ),
        ) { c ->
            val svc = PilotService.require()
            val size = svc.screenSize()
            val region = parseRegion(c.requireString("region"), size.x, size.y)
            val pattern = c.string("pattern")?.lowercase() ?: "center"
            val interval = (c.int("interval_ms") ?: 200).toLong().coerceIn(0, 2000)
            val waitMs = (c.int("wait_ms") ?: 600).toLong().coerceIn(0, 5000)
            val points = areaTapPoints(region, pattern)
            val start = SystemClock.uptimeMillis()
            runTaps(svc, points, interval, c)
            if (waitMs > 0) {
                val until = SystemClock.uptimeMillis() + waitMs
                while (!c.isCancelled) {
                    val left = until - SystemClock.uptimeMillis()
                    if (left <= 0) break
                    delay(minOf(left, 100L))
                }
            }
            val cx = region.x + region.w / 2
            val cy = region.y + region.h / 2
            settled(
                svc,
                "Tapped ${points.size} point(s) ($pattern) in ${region.x},${region.y},${region.w},${region.h} " +
                    "at center $cx,$cy in ${SystemClock.uptimeMillis() - start}ms",
            )
        },

        ToolDef(
            name = "long_press",
            title = "Long press",
            description = "Long-press an element by ref, or a screen point.",
            inputSchema = Schema.obj(
                "ref" to Schema.str("Element ref from get_screen"),
                "x" to Schema.int("X coordinate (when no ref)"),
                "y" to Schema.int("Y coordinate (when no ref)"),
                "duration_ms" to Schema.int("Press duration for point presses (default 800)"),
            ),
        ) { c ->
            val svc = PilotService.require()
            val ref = c.string("ref")
            if (ref != null) {
                val node = Screen.resolve(ref)
                guard.confirmIfSensitive("long-press", Screen.labelOf(node), appLabel(node.packageName?.toString()), c)
                val how = Actions.click(svc, node, long = true)
                settled(svc, "Long-pressed $ref ($how)")
            } else {
                val x = c.requireInt("x"); val y = c.requireInt("y")
                Screen.nodeAt(svc, x, y)?.let { guard.confirmIfSensitive("long-press", Screen.labelOf(it), appLabel(it.packageName?.toString()), c) }
                if (!Actions.tapAt(svc, x, y, (c.int("duration_ms") ?: 800).toLong().coerceIn(300, 5000), c)) {
                    throw ToolError("Gesture was cancelled")
                }
                settled(svc, "Long-pressed at $x,$y")
            }
        },

        ToolDef(
            name = "type_text",
            title = "Type text",
            description = "Put text into an input field. Without ref, types into the focused field. " +
                "mode=replace (default) replaces the content, mode=append adds to it. submit=true presses the " +
                "keyboard's action key (search/send/go) afterwards.",
            inputSchema = Schema.obj(
                "text" to Schema.str("The text to enter"),
                "ref" to Schema.str("Input element ref from get_screen (default: the focused field)"),
                "mode" to Schema.str("replace or append (default replace)", listOf("replace", "append")),
                "submit" to Schema.bool("Press the keyboard action key afterwards (default false)"),
                required = listOf("text"),
            ),
        ) { c ->
            val svc = PilotService.require()
            val text = c.rawString("text") ?: throw ToolError("Missing required argument 'text'")
            if (text.isEmpty() && c.string("mode") == "append") throw ToolError("Nothing to append")
            val node = c.string("ref")?.let { Screen.resolve(it) }
            val how = Actions.typeText(
                svc, node, text,
                append = c.string("mode") == "append",
                submit = c.bool("submit") ?: false,
                shellFallback = app.prefs.shellEnabled,
            )
            settled(svc, "Entered ${text.length} characters ($how)")
        },

        ToolDef(
            name = "scroll",
            title = "Scroll",
            description = "Scroll to reveal more content in a direction. With ref, scrolls that list (or its scrollable " +
                "parent); otherwise the largest scrollable area on screen.",
            inputSchema = Schema.obj(
                "direction" to Schema.str("Which way to reveal more content", listOf("down", "up", "left", "right")),
                "ref" to Schema.str("Element ref inside the area to scroll"),
                required = listOf("direction"),
            ),
        ) { c ->
            val svc = PilotService.require()
            val dir = c.requireString("direction").lowercase()
            if (dir !in setOf("down", "up", "left", "right")) throw ToolError("direction must be down, up, left or right")
            val how = Actions.scroll(svc, c.string("ref")?.let { Screen.resolve(it) }, dir)
            settled(svc, "Scrolled $dir ($how)")
        },

        ToolDef(
            name = "swipe",
            title = "Swipe",
            description = "Swipe from (x1,y1) to (x2,y2) in screen pixels. For lists, prefer scroll.",
            inputSchema = Schema.obj(
                "x1" to Schema.int("Start X"), "y1" to Schema.int("Start Y"),
                "x2" to Schema.int("End X"), "y2" to Schema.int("End Y"),
                "duration_ms" to Schema.int("Duration (default 300)"),
                required = listOf("x1", "y1", "x2", "y2"),
            ),
        ) { c ->
            val svc = PilotService.require()
            val ok = Actions.swipe(
                svc, c.requireInt("x1"), c.requireInt("y1"), c.requireInt("x2"), c.requireInt("y2"),
                (c.int("duration_ms") ?: 300).toLong(),
            )
            if (!ok) throw ToolError("Swipe gesture was cancelled")
            settled(svc, "Swiped")
        },

        ToolDef(
            name = "press_key",
            title = "Press key",
            description = "System navigation and keys: back, home, recents, notifications (open the shade), quick_settings, " +
                "lock_screen, power_dialog, enter (keyboard action key), volume_up, volume_down. With Shizuku and the " +
                "shell tool enabled also: wakeup, or any Android key as keycode:<NAME or number>, e.g. " +
                "keycode:KEYCODE_MEDIA_PLAY_PAUSE.",
            inputSchema = Schema.obj("key" to Schema.str("Key name"), required = listOf("key")),
        ) { c ->
            val svc = PilotService.require()
            val key = c.requireString("key").lowercase().trim()
            val global = mapOf(
                "back" to android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
                "home" to android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME,
                "recents" to android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS,
                "notifications" to android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS,
                "quick_settings" to android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS,
                "power_dialog" to android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_POWER_DIALOG,
                "lock_screen" to android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN,
            )
            when {
                key in global -> if (!svc.performGlobalAction(global.getValue(key))) throw ToolError("The system refused '$key'")
                key == "enter" -> if (!Actions.submitIme(null, app.prefs.shellEnabled)) {
                    throw ToolError("No focused input accepted the action key")
                }
                key == "volume_up" || key == "volume_down" -> app.getSystemService(AudioManager::class.java).adjustSuggestedStreamVolume(
                    if (key == "volume_up") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                    AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI,
                )
                key == "wakeup" -> {
                    requireShellOptIn("wakeup")
                    ShizukuShell.exec("input keyevent KEYCODE_WAKEUP", 3000)
                }
                key.startsWith("keycode:") -> {
                    val code = c.requireString("key").substringAfter(':').trim()
                    if (!Regex("[A-Za-z0-9_]+").matches(code)) throw ToolError("Invalid keycode")
                    requireShellOptIn("raw keycodes")
                    ShizukuShell.exec("input keyevent $code", 3000)
                }
                else -> throw ToolError("Unknown key '$key'")
            }
            settled(svc, "Pressed $key")
        },

        ToolDef(
            name = "list_apps",
            title = "List apps",
            description = "List launchable apps as 'Label — package'.",
            inputSchema = Schema.obj("filter" to Schema.str("Only apps whose label or package contains this")),
            readOnly = true,
        ) { c ->
            val f = c.string("filter")?.lowercase()
            val apps = launchableApps().filter { f == null || it.first.lowercase().contains(f) || it.second.contains(f) }
            ToolResult.text(if (apps.isEmpty()) "No matching apps" else apps.joinToString("\n") { "${it.first} — ${it.second}" })
        },

        ToolDef(
            name = "launch_app",
            title = "Launch app",
            description = "Open an app by package name or by (part of) its label, e.g. 'WhatsApp' or 'com.whatsapp'.",
            inputSchema = Schema.obj("app" to Schema.str("Package name or app label"), required = listOf("app")),
        ) { c ->
            val svc = PilotService.require()
            val q = c.requireString("app").trim()
            val apps = launchableApps()
            val match = matchApp(apps, q)
            val intent = pm.getLaunchIntentForPackage(match.second)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                ?: throw ToolError("${match.first} has no launcher activity")
            svc.startActivity(intent) // allowed from a bound accessibility service despite background-start limits
            val start = SystemClock.uptimeMillis()
            while (svc.foregroundPackage() != match.second && SystemClock.uptimeMillis() - start < 5000) {
                withTimeoutOrNull(250) { PilotService.events.first() }
            }
            settled(svc, "Launched ${match.first} (${match.second})")
        },

        ToolDef(
            name = "open_url",
            title = "Open URL",
            description = "Open a URL or deep link with the default handler: https:// pages, geo:, app deep links. " +
                "tel:, sms: and mailto: links ask the user for confirmation first.",
            inputSchema = Schema.obj("url" to Schema.str("The URL or URI"), required = listOf("url")),
        ) { c ->
            val svc = PilotService.require()
            val uri = Uri.parse(c.requireString("url"))
            when (urlDecision(uri.scheme)) {
                UrlDecision.NO_SCHEME -> throw ToolError("URL needs a scheme, e.g. https://")
                UrlDecision.BLOCK -> throw ToolError("Scheme '${uri.scheme?.lowercase()}:' is not allowed")
                UrlDecision.CONFIRM -> guard.confirm("Allow opening ${uri.scheme?.lowercase()} link?", uri.toString(), c)
                UrlDecision.ALLOW -> Unit
            }
            try {
                svc.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: ActivityNotFoundException) {
                throw ToolError("No app can open ${uri.scheme?.lowercase()}: links")
            }
            settled(svc, "Opened $uri")
        },

        ToolDef(
            name = "wait_for",
            title = "Wait for",
            description = "Wait until text appears (or disappears with gone=true) and/or an app is in the foreground. " +
                "With neither text nor package, waits until the screen stops changing.",
            inputSchema = Schema.obj(
                "text" to Schema.str("Text to look for (case-insensitive substring)"),
                "gone" to Schema.bool("Wait for the text to disappear instead (default false)"),
                "package" to Schema.str("Package that must be in the foreground"),
                "timeout_ms" to Schema.int("Maximum wait (default 10000, max 60000)"),
            ),
            readOnly = true,
        ) { c ->
            val svc = PilotService.require()
            val text = c.string("text"); val pkg = c.string("package"); val gone = c.bool("gone") ?: false
            val timeout = (c.int("timeout_ms") ?: 10_000).toLong().coerceIn(100, 60_000)
            if (text == null && pkg == null) {
                svc.waitIdle(quietMs = 500, maxMs = timeout)
                return@ToolDef ToolResult.text("Screen settled")
            }
            val start = SystemClock.uptimeMillis()
            awaitCondition(svc, text, pkg, gone, timeout, start)
        },

        ToolDef(
            name = "read_notifications",
            title = "Read notifications",
            description = "List current notifications: app, title, text, time, and a key for dismiss_notification.",
            inputSchema = Schema.obj(
                "limit" to Schema.int("Maximum notifications (default 30)"),
                "app" to Schema.str("Only notifications from this package"),
            ),
            readOnly = true,
        ) { c ->
            val l = NotifListener.instance ?: throw ToolError(
                "Notification access is not granted. Enable it for Droid MCP in the app's setup screen.",
            )
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            val filter = c.string("app")
            val items = l.activeNotifications.orEmpty()
                .filter { it.packageName != app.packageName && (filter == null || it.packageName == filter) }
                .sortedByDescending { it.postTime }
                .take((c.int("limit") ?: 30).coerceIn(1, 100))
                .map { sbn ->
                    val (title, body) = notifSummary(sbn)
                    "- [${fmt.format(Date(sbn.postTime))}] ${appLabel(sbn.packageName)}: $title — ${body.take(300)}\n  key=${sbn.key}"
                }
            ToolResult.text(if (items.isEmpty()) "No notifications" else items.joinToString("\n"))
        },

        ToolDef(
            name = "dismiss_notification",
            title = "Dismiss notification",
            description = "Dismiss a notification by the key from read_notifications. The phone's owner is asked to confirm.",
            inputSchema = Schema.obj("key" to Schema.str("Notification key"), required = listOf("key")),
            destructive = true,
        ) { c ->
            val l = NotifListener.instance ?: throw ToolError("Notification access is not granted.")
            val key = c.requireString("key")
            val sbn = l.activeNotifications.orEmpty().firstOrNull { it.key == key }
            val detail = if (sbn == null) key.take(120) else {
                val (title, body) = notifSummary(sbn)
                listOf(appLabel(sbn.packageName).orEmpty(), title, body.take(120)).filter { it.isNotBlank() }
                    .joinToString(" — ")
            }
            guard.confirm("Dismiss a notification?", detail, c)
            l.cancelNotification(key)
            ToolResult.text("Dismissed")
        },

        ToolDef(
            name = "device_info",
            title = "Device info",
            description = "Phone model, Android version, screen size, battery, lock and screen state, network addresses, " +
                "and which optional capabilities (notifications, Shizuku) are available.",
            inputSchema = Schema.obj(),
            readOnly = true,
        ) { _ ->
            val svc = PilotService.instance
            val bm = app.getSystemService(BatteryManager::class.java)
            val size = svc?.screenSize()
            val lines = listOf(
                "device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                "screen: ${size?.let { "${it.x}x${it.y}" } ?: "unknown"}, on=${app.getSystemService(PowerManager::class.java).isInteractive}, " +
                    "locked=${app.getSystemService(KeyguardManager::class.java).isKeyguardLocked}",
                "battery: ${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%, charging=${bm.isCharging}",
                "foreground app: ${svc?.foregroundPackage() ?: "unknown"}",
                "accessibility service: ${if (svc != null) "running" else "NOT running"}",
                "notification access: ${if (NotifListener.instance != null) "yes" else "no"}",
                "shizuku: ${ShizukuShell.status().label}, shell tool: ${if (app.prefs.shellEnabled) "enabled" else "disabled"}",
                "network: " + Net.addresses().joinToString(", ") { "${it.first} ${it.second}" },
            )
            ToolResult.text(lines.joinToString("\n"))
        },

        ToolDef(
            name = "shell",
            title = "Shell command",
            description = "Run a shell command with ADB-level (shell user) privileges through Shizuku, e.g. " +
                "'pm list packages', 'am start …', 'settings get …', 'dumpsys battery'. Every call asks the phone's " +
                "owner for confirmation. Returns exit code and combined output (max 64 KB).",
            inputSchema = Schema.obj(
                "command" to Schema.str("Command for sh -c"),
                "timeout_ms" to Schema.int("Timeout (default 15000, max 120000)"),
                required = listOf("command"),
            ),
            destructive = true,
            sensitive = true,
        ) { c ->
            ToolResult.text(ShizukuShell.exec(c.requireString("command"), (c.int("timeout_ms") ?: 15_000).coerceIn(500, 120_000)))
        },
    )

    // -----------------------------------------------------------------------------------------

    private fun launchableApps(): List<Pair<String, String>> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        return pm.queryIntentActivities(intent, 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
    }

    private fun drawMarks(bmp: Bitmap, snap: Screen.Snapshot) {
        val canvas = Canvas(bmp)
        val scale = max(1f, bmp.width / 1080f)
        val box = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 3f * scale; color = Color.rgb(230, 30, 90); isAntiAlias = true }
        val bg = Paint().apply { style = Paint.Style.FILL; color = Color.rgb(230, 30, 90) }
        val txt = Paint().apply { color = Color.WHITE; textSize = 26f * scale; isAntiAlias = true; isFakeBoldText = true }
        for (e in snap.elements) {
            if (!e.interactive) continue
            canvas.drawRect(RectF(e.bounds), box)
            val w = txt.measureText(e.ref) + 10 * scale
            val h = txt.textSize + 6 * scale
            val left = e.bounds.left.toFloat()
            val top = (e.bounds.top - h).coerceAtLeast(0f)
            canvas.drawRect(left, top, left + w, top + h, bg)
            canvas.drawText(e.ref, left + 5 * scale, top + h - 7 * scale, txt)
        }
    }

    private fun storeBaseline(key: String, snapshot: ScreenSense.FrameSnapshot) {
        if (!screenshotBaselines.containsKey(key) && screenshotBaselines.size >= 8) {
            val oldest = screenshotBaselines.keys.firstOrNull() ?: return
            screenshotBaselines.remove(oldest)
        }
        screenshotBaselines.remove(key)
        screenshotBaselines[key] = snapshot
    }

    private fun touchBaseline(key: String) {
        val snapshot = screenshotBaselines.remove(key) ?: return
        screenshotBaselines[key] = snapshot
    }

    private fun scaledSize(w: Int, h: Int, maxSize: Int): Pair<Int, Int> {
        val longest = max(w, h)
        if (longest <= maxSize) return w to h
        val f = maxSize.toFloat() / longest
        return max(1, (w * f).roundToInt()) to max(1, (h * f).roundToInt())
    }

    private fun encode(src: Bitmap, maxSize: Int, quality: Int): String {
        val (w, h) = scaledSize(src.width, src.height, maxSize)
        val bmp = if (w != src.width || h != src.height) Bitmap.createScaledBitmap(src, w, h, true) else src
        val out = ByteArrayOutputStream()
        val encoded = bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (bmp !== src) bmp.recycle()
        if (!encoded) throw ToolError("Could not encode the screenshot as JPEG")
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
