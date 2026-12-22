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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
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

    private suspend fun screenshotOnce(call: ToolCall?): Bitmap {
        val delivered = java.util.concurrent.atomic.AtomicReference<Bitmap?>(null)
        val watcher = java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.Job?>(null)
        val watchScope = CoroutineScope(coroutineContext)
        try {
            val bitmap = withTimeoutOrNull(SCREENSHOT_TIMEOUT_MS) {
                suspendCancellableCoroutine { c ->
                    if (call != null) {
                        // Cancel only this capture when the client cancels; the caller can still report applied taps.
                        val job = watchScope.launch {
                            while (!call.isCancelled && c.isActive) delay(50)
                            if (call.isCancelled && c.isActive) c.resumeWithException(ToolCancelledException())
                        }
                        watcher.set(job)
                        c.invokeOnCancellation { job.cancel() }
                    }
                    takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                        override fun onSuccess(result: ScreenshotResult) {
                            val hb = result.hardwareBuffer
                            val bmp = Bitmap.wrapHardwareBuffer(hb, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, true)
                            hb.close()
                            if (bmp == null) {
                                if (c.isActive) c.resumeWithException(ToolError("Screenshot failed: could not decode buffer"))
                                return
                            }
                            if (!c.isActive) {
                                bmp.recycle()
                                return
                            }
                            // Track ownership until delivery succeeds; recycle on cancellation/timeout.
                            delivered.set(bmp)
                            c.resume(bmp) { _, _, _ ->
                                if (delivered.compareAndSet(bmp, null)) bmp.recycle()
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            if (!c.isActive) return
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
                            c.resumeWithException(err)
                        }
                    })
                }
            }
            if (bitmap == null) {
                // The outer timeout may discard a value delivered at the boundary; recycle our copy if so.
                delivered.getAndSet(null)?.recycle()
                throw ToolError(
                    "Screenshot timed out after ${SCREENSHOT_TIMEOUT_MS / 1000}s: the screen may be off or locked",
                )
            }
            delivered.set(null) // ownership transfers to the caller
            return bitmap
        } finally {
            watcher.get()?.cancel()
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
