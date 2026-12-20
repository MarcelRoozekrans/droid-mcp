package io.github.droidmcp.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.JsonObject
import java.util.Collections
import java.util.HashSet
import java.util.concurrent.Executors

class SessionStoreTest {
    private var now = 0L

    private fun store(ttlMs: Long = 1000, max: Int = 2) = SessionStore(ttlMs, max) { now }

    @Test fun touchAcceptsLiveAndSlidesTheExpiry() {
        val s = store()
        val id = s.create()
        now = 900
        assertTrue(s.touch(id))
        now = 1800 // 900 ms after the last use, so still inside the sliding window
        assertTrue(s.touch(id))
    }

    @Test fun idleSessionsExpire() {
        val s = store()
        val id = s.create()
        now = 1001
        assertFalse(s.touch(id))
        assertEquals(0, s.size)
    }

    @Test fun unknownAndRemovedSessionsAreRejected() {
        val s = store()
        assertFalse(s.touch("nope"))
        val id = s.create()
        s.remove(id)
        assertFalse(s.touch(id))
    }

    @Test fun capEvictsTheLeastRecentlyUsed() {
        val s = store(max = 2)
        val a = s.create()
        now = 1
        val b = s.create()
        now = 2
        val c = s.create()
        assertEquals(2, s.size)
        assertFalse(s.touch(a))
        assertTrue(s.touch(b))
        assertTrue(s.touch(c))
    }

    @Test fun expiredIdsAreDroppedWhenANewOneIsCreated() {
        val s = store(ttlMs = 100, max = 10)
        s.create()
        now = 101
        s.create()
        assertEquals(1, s.size)
    }

    @Test fun capEvictsTheLeastRecentlyUsedNotTheOldestCreated() {
        val s = store(max = 2)
        val a = s.create()
        now = 1
        val b = s.create()
        now = 2
        assertTrue(s.touch(a)) // a is now newer than b, although it was created first
        val c = s.create()
        assertEquals(2, s.size)
        assertFalse(s.touch(b))
        assertTrue(s.touch(a))
        assertTrue(s.touch(c))
    }

    @Test fun busySessionsAreNotEvictedOrExpired() {
        val s = store(ttlMs = 1000, max = 2)
        val a = s.create()
        val stateA = s.acquire(a)!!
        val call = ToolCall("batch", JsonObject(emptyMap()))
        assertEquals(SessionState.Admission.Accepted, stateA.admit("1", call))
        now = 10
        val b = s.create()
        now = 20
        val c = s.create() // a is oldest but busy: b is evicted instead
        assertTrue(s.touch(a))
        assertFalse(s.touch(b))
        assertTrue(s.touch(c))
        assertFalse(call.isCancelled)

        now = 5000 // past the TTL, but a still has an active call
        assertTrue(s.touch(a))
        assertFalse(call.isCancelled)

        stateA.release("1", call)
        now = 50_000
        s.create() // now idle and expired, a is dropped
        assertFalse(s.touch(a))
        assertFalse(call.isCancelled)
    }

    @Test fun releasingALeaseRefreshesLastUsed() {
        val s = store(ttlMs = 1000, max = 2)
        val a = s.create() // now = 0
        val stateA = s.acquireLease(a)!!
        now = 600
        s.releaseLease(a, stateA) // lastUsed becomes 600
        now = 1200 // 1200ms after creation, but only 600ms after the lease ended
        assertTrue(s.touch(a))
    }

    @Test fun tryCreateReturnsNullWhenEverySessionIsBusy() {
        val s = store(max = 1)
        val a = s.create()
        val stateA = s.acquire(a)!!
        val call = ToolCall("batch", JsonObject(emptyMap()))
        assertEquals(SessionState.Admission.Accepted, stateA.admit("1", call))
        assertNull(s.tryCreate())
        assertEquals(1, s.size)
        assertTrue(s.touch(a))

        stateA.release("1", call)
        val b = s.tryCreate()
        assertTrue(b != null)
        assertFalse(s.touch(a))
        assertTrue(s.touch(b!!))
    }

    @Test fun aLeasedSessionIsNotEvictedUntilItsRequestReleasesTheLease() {
        val s = store(max = 1)
        val a = s.create()
        val stateA = s.acquireLease(a)!!
        assertNull(s.tryCreate())
        assertEquals(1, s.size)
        assertTrue(s.touch(a))

        stateA.releaseLease()
        val b = s.tryCreate()
        assertTrue(b != null)
        assertFalse(s.touch(a))
        assertTrue(s.touch(b!!))
    }

    @Test fun closeIfIdleRefusesBusyAndClosesIdleAtomically() {
        val state = SessionState()
        val first = ToolCall("batch", JsonObject(emptyMap()))
        val second = ToolCall("batch", JsonObject(emptyMap()))
        assertEquals(SessionState.Admission.Accepted, state.admit("1", first))
        assertFalse(state.closeIfIdle())
        assertEquals(SessionState.Admission.Accepted, state.admit("2", second))
        state.release("1", first)
        state.release("2", second)
        assertTrue(state.closeIfIdle())
        assertEquals(SessionState.Admission.Closed, state.admit("3", ToolCall("batch", JsonObject(emptyMap()))))
    }

    @Test fun concurrentCreatesStayBoundedAndUnique() {
        val s = store(ttlMs = 60_000, max = 8)
        val pool = Executors.newFixedThreadPool(8)
        val ids = Collections.synchronizedSet(HashSet<String>())
        try {
            (1..200).map { pool.submit { ids.add(s.create()) } }.forEach { it.get() }
        } finally {
            pool.shutdown()
        }
        assertEquals(200, ids.size)
        assertTrue("size=${s.size}", s.size <= 8)
    }
}
