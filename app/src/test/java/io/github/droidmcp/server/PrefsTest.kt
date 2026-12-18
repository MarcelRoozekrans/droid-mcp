package io.github.droidmcp.server

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PrefsTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()

    @Test fun defaultsAreTheDocumentedOnes() {
        val p = Prefs(ctx)
        assertEquals(8765, p.port)
        assertEquals(BindMode.TAILSCALE, p.bindMode)
        assertFalse(p.serverEnabled)
        assertTrue(p.confirmSensitive)
        assertFalse(p.shellEnabled)
        assertFalse(p.keepAwake)
        assertFalse(p.startOnBoot)
        assertEquals(Prefs.DEFAULT_PATTERN, p.sensitivePattern)
    }

    @Test fun theTokenIs256BitsOfUrlSafeText() {
        val p = Prefs(ctx)
        val token = p.token
        assertEquals(43, token.length) // 32 bytes, base64url, no padding
        assertTrue(token.matches(Regex("[A-Za-z0-9_-]+")))
        assertEquals(token, p.token) // stable until regenerated
        assertEquals(token, Prefs(ctx).token) // and persisted
    }

    @Test fun regeneratingInvalidatesTheOldToken() {
        val p = Prefs(ctx)
        val first = p.token
        val second = p.regenerateToken()
        assertNotEquals(first, second)
        assertEquals(second, p.token)
        assertEquals(second, Prefs(ctx).token)
    }

    @Test fun settingsSurviveANewInstance() {
        Prefs(ctx).apply {
            port = 9000
            bindMode = BindMode.LOCALHOST
            shellEnabled = true
            confirmSensitive = false
            sensitivePattern = "yes"
            keepAwake = true
            startOnBoot = true
            serverEnabled = true
        }

        Prefs(ctx).apply {
            assertEquals(9000, port)
            assertEquals(BindMode.LOCALHOST, bindMode)
            assertTrue(shellEnabled)
            assertFalse(confirmSensitive)
            assertEquals("yes", sensitivePattern)
            assertTrue(keepAwake)
            assertTrue(startOnBoot)
            assertTrue(serverEnabled)
        }
    }

    @Test fun anUnknownStoredBindModeFallsBackToTailscale() {
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("bind", "GARBAGE").commit()
        assertEquals(BindMode.TAILSCALE, Prefs(ctx).bindMode)
    }
}
