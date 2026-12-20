package io.github.droidmcp.mcp

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Live MCP session ids.
 *
 * A client keeps one id for the life of its connection, and a client that goes away never sends
 * DELETE. Without an expiry the set would grow for as long as the server runs, and an id that
 * leaks would stay valid forever. The expiry slides on every use; [max] bounds the memory in the
 * worst case, evicting the least recently used id. Each id owns a [SessionState] whose calls are
 * cancelled when the id is removed, expires or is evicted.
 */
class SessionStore(
    private val ttlMs: Long = 24 * 60 * 60 * 1000L,
    private val max: Int = 64,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry(val state: SessionState, var lastUsed: Long)
    private val seen = ConcurrentHashMap<String, Entry>()

    /** Creates and records a new id, after dropping expired *idle* sessions.
     * A session with active or queued calls is never evicted or closed here, so another client's
     * initialize cannot stop work that was already accepted; it becomes evictable when it is idle. */
    @Synchronized
    fun create(): String {
        val now = clock()
        seen.entries.removeIf { entry ->
            val expired = now - entry.value.lastUsed > ttlMs && !entry.value.state.hasActiveCalls()
            if (expired) entry.value.state.close()
            expired
        }
        while (seen.size >= max) {
            val oldest = seen.entries
                .filter { !it.value.state.hasActiveCalls() }
                .minByOrNull { it.value.lastUsed }?.key ?: break
            seen.remove(oldest)?.state?.close()
        }
        return UUID.randomUUID().toString().also { seen[it] = Entry(SessionState(), now) }
    }

    /** The state of a live [id], sliding its expiry; null when the id is unknown or expired idle. */
    @Synchronized
    fun acquire(id: String): SessionState? {
        val now = clock()
        val entry = seen[id] ?: return null
        if (now - entry.lastUsed > ttlMs && !entry.state.hasActiveCalls()) {
            seen.remove(id)
            entry.state.close()
            return null
        }
        entry.lastUsed = now
        return entry.state
    }

    /** True if [id] is a live session; refreshes its expiry. */
    fun touch(id: String): Boolean = acquire(id) != null

    /** Ends [id] and cancels its active calls. */
    @Synchronized
    fun remove(id: String) {
        seen.remove(id)?.state?.close()
    }

    /** Ends every session, e.g. when the listener stops. */
    @Synchronized
    fun clear() {
        seen.values.forEach { it.state.close() }
        seen.clear()
    }

    val size: Int get() = seen.size
}
