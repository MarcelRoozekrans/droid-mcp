package io.github.droidmcp.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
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
