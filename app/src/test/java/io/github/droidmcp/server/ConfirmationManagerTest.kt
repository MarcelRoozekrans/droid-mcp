package io.github.droidmcp.server

import android.app.NotificationManager
import android.content.Context
import io.github.droidmcp.mcp.ToolCall
import io.github.droidmcp.mcp.ToolCancelledException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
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

    @Test fun aCancelledCallDismissesThePendingPromptPromptly() = runBlocking {
        supervisorScope {
            val confirm = ConfirmationManager(ctx)
            val call = ToolCall("tap", JsonObject(emptyMap()))
            val answer = async(Dispatchers.Default) { confirm.request("Allow?", "detail", timeoutMs = 5_000, call = call) }
            try {
                postedNotificationId()
                call.cancel()
                val failure = runCatching { withTimeout(2_000) { answer.await() } }.exceptionOrNull()
                assertTrue("expected cancellation, got $failure", failure is ToolCancelledException)
                assertTrue("the confirmation notification should be gone", shadowOf(nm).activeNotifications.isEmpty())
            } finally {
                answer.cancel()
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun anAllowedConfirmationIsVoidedIfTheCallWasCancelled() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val confirm = ConfirmationManager(ctx)
        val call = ToolCall("tap", JsonObject(emptyMap()))
        val answer = async(dispatcher) { runCatching { confirm.request("Allow?", "detail", timeoutMs = 5_000, call = call) } }
        runCurrent()
        val id = shadowOf(nm).activeNotifications.single().id
        confirm.resolve(id, true)
        call.cancel()
        advanceUntilIdle()
        val failure = answer.await().exceptionOrNull()
        assertTrue("expected cancellation, got $failure", failure is ToolCancelledException)
    }

    @Test fun aCompletedDenialIsNotReplacedByALaterCancellation() = runBlocking {
        val confirm = ConfirmationManager(ctx)
        val call = ToolCall("tap", JsonObject(emptyMap()))
        val answer = async(Dispatchers.Default) { confirm.request("Allow?", "detail", timeoutMs = 5_000, call = call) }
        try {
            val id = postedNotificationId()
            confirm.resolve(id, false)
            call.cancel()
            assertFalse(withTimeout(2_000) { answer.await() })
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
