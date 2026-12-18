package io.github.droidmcp.mcp

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Live MCP session ids.
 *
 * A client keeps one id for the life of its connection, and a client that goes away never sends
 * DELETE. Without an expiry the set would grow for as long as the server runs, and an id that
 * leaks would stay valid forever. The expiry slides on every use; [max] bounds the memory in the
 * worst case, evicting the least recently used id.
 */
class SessionStore(
    private val ttlMs: Long = 24 * 60 * 60 * 1000L,
    private val max: Int = 64,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val seen = ConcurrentHashMap<String, Long>()

    /** Creates and records a new id, after dropping the ones that have expired. */
    @Synchronized
    fun create(): String {
        val now = clock()
        seen.entries.removeIf { now - it.value > ttlMs }
        while (seen.size >= max) {
            val oldest = seen.entries.minByOrNull { it.value }?.key ?: break
            seen.remove(oldest)
        }
        return UUID.randomUUID().toString().also { seen[it] = now }
    }

    /** True if [id] is a live session; refreshes its expiry. */
    @Synchronized
    fun touch(id: String): Boolean {
        val now = clock()
        val last = seen[id] ?: return false
        if (now - last > ttlMs) {
            seen.remove(id)
            return false
        }
        seen[id] = now
        return true
    }

    @Synchronized
    fun remove(id: String) {
        seen.remove(id)
    }

    /** Ends every session, e.g. when the listener stops. */
    @Synchronized
    fun clear() {
        seen.clear()
    }

    val size: Int get() = seen.size
}
