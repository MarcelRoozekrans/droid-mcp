package io.github.droidmcp.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import io.github.droidmcp.mcp.GestureTimeoutException
import io.github.droidmcp.mcp.ToolCall
import io.github.droidmcp.mcp.ToolCancelledException
import io.github.droidmcp.mcp.ToolError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class PilotService : AccessibilityService() {

    @Volatile var lastEventAt = 0L; private set
    @Volatile var lastPackage: String? = null; private set
    @Volatile var lastActivity: String? = null; private set

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        lastEventAt = SystemClock.uptimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            val cls = event.className?.toString()
            if (pkg != null && pkg != "com.android.systemui") {
                lastPackage = pkg
                // Window state changes also fire for dialogs and widgets; keep only activity-like names.
                if (cls != null && !cls.startsWith("android.widget.") && !cls.startsWith("android.view.")) {
                    lastActivity = cls
                }
            }
        }
        _events.tryEmit(Unit)
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** The package that owns the active (focused) window. */
    fun foregroundPackage(): String? =
        runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull() ?: lastPackage

    @Suppress("DEPRECATION")
    fun screenSize(): Point {
        val d = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        return Point().also { d.getRealSize(it) }
    }

    /** Waits until no accessibility events arrived for [quietMs] (the UI settled), up to [maxMs]. */
    suspend fun waitIdle(quietMs: Long = 300, maxMs: Long = 2500) {
        val start = SystemClock.uptimeMillis()
        delay(80) // let the action's first events arrive
        while (SystemClock.uptimeMillis() - start < maxMs) {
            val quietFor = SystemClock.uptimeMillis() - lastEventAt
            if (quietFor >= quietMs) return
            delay((quietMs - quietFor).coerceIn(30, 150))
        }
    }

    suspend fun gesture(g: GestureDescription, call: ToolCall? = null): Boolean {
        val completed = withTimeoutOrNull(GESTURE_TIMEOUT_MS) {
            suspendCancellableCoroutine { c ->
                val callback = object : GestureResultCallback() {
                    override fun onCompleted(d: GestureDescription?) { if (c.isActive) c.resume(true) }
                    override fun onCancelled(d: GestureDescription?) { if (c.isActive) c.resume(false) }
                }
                // Submission is ordered against `cancel()`: when the call is cancelled first, no gesture is
                // dispatched; when dispatchGesture runs first, the tap counts as already sent.
                val dispatched = if (call == null) dispatchGesture(g, callback, null)
                else call.ifActive { dispatchGesture(g, callback, null) }
                when {
                    dispatched == null -> if (c.isActive) c.resumeWithException(ToolCancelledException())
                    !dispatched && c.isActive -> c.resume(false)
                }
            }
        }
        return completed ?: throw GestureTimeoutException(
            "Gesture timed out after ${GESTURE_TIMEOUT_MS / 1000}s: the screen may be off or locked",
        )
    }

    suspend fun screenshot(call: ToolCall? = null): Bitmap {
        repeat(3) { attempt ->
            if (call?.isCancelled == true) throw ToolCancelledException()
            try {
                return screenshotOnce(call)
            } catch (e: RetryableScreenshot) {
                val wait = 350L * (attempt + 1) // system allows ~1 screenshot per 333 ms
                if (call == null) {
                    delay(wait)
                } else {
                    val until = SystemClock.uptimeMillis() + wait
                    while (!call.isCancelled) {
                        val left = until - SystemClock.uptimeMillis()
                        if (left <= 0) break
                        delay(minOf(left, 100L))
                    }
                }
            }
        }
        if (call?.isCancelled == true) throw ToolCancelledException()
        throw ToolError("Screenshot failed: rate limited by the system, try again")
    }

    private class RetryableScreenshot : Exception()

    private sealed interface ShotOutcome {
        class Image(val bitmap: Bitmap) : ShotOutcome
        class Failure(val error: Throwable) : ShotOutcome
    }

    private suspend fun screenshotOnce(call: ToolCall?): Bitmap {
        // A channel gives atomic single-consumer delivery between the main-thread callback and
        // timeout/cancellation; an undelivered bitmap is recycled exactly once.
        val channel = Channel<ShotOutcome>(
            capacity = 1,
            onUndeliveredElement = { outcome ->
                if (outcome is ShotOutcome.Image) outcome.bitmap.recycle()
            },
        )
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val hb = result.hardwareBuffer
                val bmp = try {
                    Bitmap.wrapHardwareBuffer(hb, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, true)
                } catch (e: Exception) {
                    channel.trySend(
                        ShotOutcome.Failure(ToolError("Screenshot failed: could not decode buffer: ${e.message}")),
                    )
                    return
                } finally {
                    hb.close()
                }
                if (bmp == null) {
                    channel.trySend(ShotOutcome.Failure(ToolError("Screenshot failed: could not decode buffer")))
                    return
                }
                if (channel.trySend(ShotOutcome.Image(bmp)).isFailure) bmp.recycle()
            }

            override fun onFailure(errorCode: Int) {
                val err: Throwable = when (errorCode) {
                    ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> RetryableScreenshot()
                    ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> ToolError(
                        "Screenshot blocked: the app on screen is marked secure (FLAG_SECURE). " +
                            "Use get_screen instead; the element list usually still works.",
                    )
                    ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
                        ToolError("Screenshot failed: the accessibility service lacks screenshot access")
                    else -> ToolError("Screenshot failed (error code $errorCode)")
                }
                channel.trySend(ShotOutcome.Failure(err))
            }
        })
        var received: ShotOutcome? = null
        try {
            val outcome = try {
                withTimeoutOrNull(SCREENSHOT_TIMEOUT_MS) {
                    if (call == null) {
                        channel.receive().also { received = it }
                    } else {
                        coroutineScope {
                            val watcher = launch {
                                while (!call.isCancelled) delay(50)
                                channel.cancel()
                            }
                            try {
                                channel.receive().also { received = it }
                            } finally {
                                watcher.cancel()
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                if (call?.isCancelled == true) throw ToolCancelledException() else throw e
            }
            if (outcome == null) {
                throw ToolError(
                    "Screenshot timed out after ${SCREENSHOT_TIMEOUT_MS / 1000}s: the screen may be off or locked",
                )
            }
            return when (outcome) {
                is ShotOutcome.Image -> {
                    received = null // ownership transfers to the caller
                    outcome.bitmap
                }
                is ShotOutcome.Failure -> {
                    received = null
                    throw outcome.error
                }
            }
        } finally {
            channel.cancel()
            // If timeout or cancellation discarded an image after receive(), recycle it here.
            (received as? ShotOutcome.Image)?.bitmap?.recycle()
        }
    }

    companion object {
        /** Upper bounds so a callback that never fires cannot hold the MCP tool mutex forever. */
        private const val GESTURE_TIMEOUT_MS = 10_000L
        private const val SCREENSHOT_TIMEOUT_MS = 5_000L
        @Volatile var instance: PilotService? = null; private set

        private val _events = MutableSharedFlow<Unit>(
            extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val events: SharedFlow<Unit> = _events

        fun require(): PilotService = instance ?: throw ToolError(
            "The Droid MCP accessibility service is not running. On the phone, open Droid MCP " +
                "and enable it under Settings › Accessibility.",
        )
    }
}
