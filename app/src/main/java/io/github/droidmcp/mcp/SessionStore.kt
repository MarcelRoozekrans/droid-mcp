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

    /** Creates and records a new id, after dropping expired idle sessions. Throws when all
     * [max] sessions own active or queued calls, so initialize can ask the client to retry later. */
    fun create(): String = tryCreate() ?: throw IllegalStateException("All $max sessions are busy")

    /**
     * Creates and records a new id, or null when all [max] sessions are busy. Expired sessions and
     * capacity victims are closed through [SessionState.closeIfIdle], atomically with admission:
     * a session with active or queued calls is never closed or evicted here, so another client's
     * initialize cannot stop work that was already accepted.
     */
    @Synchronized
    fun tryCreate(): String? {
        val now = clock()
        for (entry in seen.entries.toList()) {
            val value = entry.value
            if (now - value.lastUsed > ttlMs && value.state.closeIfIdle()) {
                seen.remove(entry.key, value)
            }
        }
        while (seen.size >= max) {
            var evicted = false
            for (entry in seen.entries.sortedBy { it.value.lastUsed }) {
                if (entry.value.state.closeIfIdle()) {
                    seen.remove(entry.key, entry.value)
                    evicted = true
                    break
                }
            }
            if (!evicted) return null
        }
        return UUID.randomUUID().toString().also { seen[it] = Entry(SessionState(), now) }
    }

    /** The state of a live [id] under a request lease, sliding its expiry; null when the id is
     * unknown, expired idle or already closed. Release the lease with [SessionState.releaseLease]. */
    @Synchronized
    fun acquireLease(id: String): SessionState? {
        val now = clock()
        val entry = seen[id] ?: return null
        if (now - entry.lastUsed > ttlMs && entry.state.closeIfIdle()) {
            seen.remove(id, entry)
            return null
        }
        if (!entry.state.retain()) {
            seen.remove(id, entry)
            return null
        }
        entry.lastUsed = now
        return entry.state
    }

    /** Releases a lease acquired with [acquireLease] and refreshes the session's last-used time,
     * so a long request does not leave a just-used session looking expired or least recent. */
    @Synchronized
    fun releaseLease(id: String, state: SessionState) {
        val entry = seen[id]
        if (entry != null && entry.state === state) entry.lastUsed = clock()
        state.releaseLease()
    }

    /** The state of a live [id], sliding its expiry; null when the id is unknown or expired idle. */
    @Synchronized
    fun acquire(id: String): SessionState? {
        val now = clock()
        val entry = seen[id] ?: return null
        if (now - entry.lastUsed > ttlMs && entry.state.closeIfIdle()) {
            seen.remove(id, entry)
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
