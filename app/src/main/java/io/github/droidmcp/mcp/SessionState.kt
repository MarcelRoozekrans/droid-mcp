package io.github.droidmcp.mcp

/**
 * Cancellation and admission state of one MCP session.
 *
 * Requests admitted before the session is deleted keep this object. [close] cancels their registered
 * calls and [admit] refuses later ones, so an accepted batch or a concurrent POST cannot start new
 * work after DELETE. Once the store drops the session and the in-flight requests finish, the object
 * is garbage collected; there is no tombstone table.
 */
class SessionState {
    enum class Admission { Accepted, Duplicate, Closed }

    /** Stable identity for per-session tool state such as screenshot change baselines. */
    val key: String = java.util.UUID.randomUUID().toString()

    private val lock = Any()
    private var closed = false
    private var leases = 0
    private val active = HashMap<String, ToolCall>()

    /** Registers [call] under [requestId]; refuses duplicates and calls after [close]. */
    fun admit(requestId: String, call: ToolCall): Admission = synchronized(lock) {
        if (closed) {
            call.cancel()
            Admission.Closed
        } else if (active.containsKey(requestId)) {
            Admission.Duplicate
        } else {
            active[requestId] = call
            Admission.Accepted
        }
    }

    fun release(requestId: String, call: ToolCall) {
        synchronized(lock) {
            if (active[requestId] === call) active.remove(requestId)
        }
    }

    fun cancelRequest(requestId: String) {
        synchronized(lock) { active[requestId]?.cancel() }
    }

    /** True while any call admitted under this session is running or queued. */
    fun hasActiveCalls(): Boolean = synchronized(lock) { active.isNotEmpty() }

    /** Closes the session only when it has no active or queued calls and no HTTP request is
     * holding a lease, atomically with admission. Returns false when busy, leaving the session
     * open; DELETE still uses the unconditional [close]. */
    fun closeIfIdle(): Boolean = synchronized(lock) {
        if (active.isNotEmpty() || leases > 0) return false
        closed = true
        return true
    }

    /** Holds a lease for a validated HTTP request so eviction/expiry cannot close the session
     * before the request's calls are admitted. Returns false when the session is already closed. */
    fun retain(): Boolean = synchronized(lock) {
        if (closed) return false
        leases++
        return true
    }

    fun releaseLease() {
        synchronized(lock) { if (leases > 0) leases-- }
    }

    fun close() {
        synchronized(lock) {
            closed = true
            active.values.forEach { it.cancel() }
            active.clear()
        }
    }
}
