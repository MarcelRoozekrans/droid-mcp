package io.github.droidmcp.server

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.droidmcp.App
import io.github.droidmcp.R
import io.github.droidmcp.mcp.ToolCall
import io.github.droidmcp.mcp.ToolCancelledException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Asks the phone's owner to allow or deny an action, using a heads-up notification.
 * Fails closed: no answer within the timeout, or notifications blocked, means "deny".
 *
 * The agent can't approve its own request by tapping "Allow": tool calls are serialized
 * (see McpDispatcher), so no other tool can run while a confirmation is pending.
 */
class ConfirmationManager(private val ctx: Context) {
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<Boolean>>()
    private val ids = AtomicInteger(1000)
    private val nm = ctx.getSystemService(NotificationManager::class.java)

    suspend fun request(
        title: String, detail: String, timeoutMs: Long = 60_000, call: ToolCall? = null,
    ): Boolean {
        if (!nm.areNotificationsEnabled()) return false
        if (call?.isCancelled == true) throw ToolCancelledException()
        val id = ids.incrementAndGet()
        val answer = CompletableDeferred<Boolean>()
        pending[id] = answer

        fun action(allow: Boolean, label: String) = Notification.Action.Builder(
            null, label,
            PendingIntent.getBroadcast(
                ctx, id * 2 + if (allow) 1 else 0,
                Intent(ctx, ConfirmReceiver::class.java).putExtra("id", id).putExtra("allow", allow),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        ).build()

        val n = Notification.Builder(ctx, Notifications.CH_CONFIRM)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(Notification.BigTextStyle().bigText(detail))
            .setCategory(Notification.CATEGORY_CALL)
            .setOngoing(true)
            .setAutoCancel(false)
            .addAction(action(false, "Deny"))
            .addAction(action(true, "Allow"))
            .setTimeoutAfter(timeoutMs)
            .build()
        nm.notify(id, n)

        return try {
            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            var result: Boolean? = null
            while (result == null) {
                // A completed answer takes precedence over a cancellation racing with it, so an
                // owner's denial keeps its no-retry text. Cancellation is thrown, not inferred later.
                if (answer.isCompleted) {
                    result = answer.await()
                    break
                }
                if (call?.isCancelled == true) {
                    if (answer.isCompleted) {
                        result = answer.await()
                        break
                    }
                    throw ToolCancelledException()
                }
                val remainingMs = (deadline - System.nanoTime()) / 1_000_000
                if (remainingMs <= 0) break
                result = withTimeoutOrNull(minOf(remainingMs, CANCEL_POLL_MS)) { answer.await() }
            }
            val allowed = result ?: false
            // An Allow that races with a cancellation must not let the action start.
            if (allowed && call?.isCancelled == true) throw ToolCancelledException()
            allowed
        } finally {
            pending.remove(id)
            nm.cancel(id)
        }
    }

    private companion object {
        const val CANCEL_POLL_MS = 100L
    }

    fun resolve(id: Int, allow: Boolean) {
        pending[id]?.complete(allow)
    }
}

class ConfirmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        App.instance.confirm.resolve(intent.getIntExtra("id", -1), intent.getBooleanExtra("allow", false))
    }
}
