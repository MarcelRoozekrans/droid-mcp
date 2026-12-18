package io.github.droidmcp.server

import android.app.NotificationManager
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class ConfirmationManagerTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private val nm = ctx.getSystemService(NotificationManager::class.java)

    @Test fun anUnansweredRequestFailsClosed() = runBlocking {
        assertFalse(ConfirmationManager(ctx).request("Allow?", "detail", timeoutMs = 50))
    }

    @Test fun blockedNotificationsFailClosed() = runBlocking {
        shadowOf(nm).setNotificationsEnabled(false)
        assertFalse(ConfirmationManager(ctx).request("Allow?", "detail", timeoutMs = 5_000))
    }

    @Test fun anAllowFromThePhoneIsPassedThrough() = runBlocking {
        val confirm = ConfirmationManager(ctx)
        val answer = async(Dispatchers.Default) { confirm.request("Allow?", "detail", timeoutMs = 5_000) }
        try {
            confirm.resolve(postedNotificationId(), true)
            assertTrue(answer.await())
        } finally {
            answer.cancel()
        }
    }

    @Test fun aDenyFromThePhoneIsPassedThrough() = runBlocking {
        val confirm = ConfirmationManager(ctx)
        val answer = async(Dispatchers.Default) { confirm.request("Allow?", "detail", timeoutMs = 5_000) }
        try {
            confirm.resolve(postedNotificationId(), false)
            assertFalse(answer.await())
        } finally {
            answer.cancel()
        }
    }

    /** The request posts its notification before it waits, so the id is available after a short poll. */
    private fun postedNotificationId(): Int {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            val active = shadowOf(nm).activeNotifications
            if (active.isNotEmpty()) return active[0].id
            Thread.sleep(10)
        }
        throw AssertionError("the confirmation notification was never posted")
    }
}
