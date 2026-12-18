package io.github.droidmcp.server

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class AuditLogTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()

    @Test fun keepsTheNewest200EntriesInMemory() {
        val log = AuditLog(ctx)
        repeat(205) { log.add("call $it") }
        val tail = log.tail.value
        assertEquals(200, tail.size)
        assertTrue(tail.first().endsWith("call 204"))
        assertFalse(tail.any { it.endsWith("call 4") })
    }

    @Test fun writesTheFileAndClearsIt() {
        val log = AuditLog(ctx)
        log.add("one")
        log.add("two")
        val file = File(ctx.filesDir, "audit.log")
        assertTrue(file.exists())
        assertEquals(2, file.readLines().size)
        assertTrue(file.readText().contains("one"))

        log.clear()
        assertTrue(log.tail.value.isEmpty())
        assertFalse(file.exists())
    }

    @Test fun entriesAreTimestamped() {
        val log = AuditLog(ctx)
        log.add("x")
        assertTrue(
            log.tail.value.single().matches(Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}  x""")),
        )
    }
}
