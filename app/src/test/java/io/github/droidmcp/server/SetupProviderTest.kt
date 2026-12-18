package io.github.droidmcp.server

import android.os.Process
import io.github.droidmcp.App
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowBinder

@RunWith(RobolectricTestRunner::class)
class SetupProviderTest {
    private val prefs = App.instance.prefs
    private val provider = Robolectric.buildContentProvider(SetupProvider::class.java).create().get()

    @After fun restoreCallingUid() = ShadowBinder.setCallingUid(Process.myUid())

    @Test fun onlyAdbMayConfigure() {
        ShadowBinder.setCallingUid(10123)
        val r = provider.call(SetupProvider.METHOD, "bind=ALL,port=9000", null)
        assertTrue(r.getString("error")!!.contains("only adb"))
        assertNull(r.getString("token"))
        assertEquals(8765, prefs.port)
    }

    @Test fun anInvalidPortLeavesEverySettingAlone() {
        ShadowBinder.setCallingUid(Process.SHELL_UID)
        prefs.bindMode = BindMode.TAILSCALE
        prefs.port = 8765

        val r = provider.call(SetupProvider.METHOD, "bind=ALL,port=80", null)

        assertTrue(r.getString("error")!!.contains("port"))
        assertEquals(BindMode.TAILSCALE, prefs.bindMode)
        assertEquals(8765, prefs.port)
    }

    @Test fun anUnknownBindModeLeavesEverySettingAlone() {
        ShadowBinder.setCallingUid(Process.SHELL_UID)
        prefs.bindMode = BindMode.TAILSCALE
        prefs.port = 8765

        val r = provider.call(SetupProvider.METHOD, "bind=NOPE,port=9000", null)

        assertTrue(r.getString("error")!!.contains("unknown bind mode"))
        assertEquals(BindMode.TAILSCALE, prefs.bindMode)
        assertEquals(8765, prefs.port)
    }

    @Test fun validSettingsAreAppliedAndTheTokenReturned() {
        ShadowBinder.setCallingUid(Process.SHELL_UID)

        val r = provider.call(SetupProvider.METHOD, "bind=localHost,port=9000", null)

        assertNull(r.getString("error"))
        assertEquals(BindMode.LOCALHOST, prefs.bindMode)
        assertEquals(9000, prefs.port)
        assertEquals(prefs.token, r.getString("token"))
        assertEquals(9000, r.getInt("port"))
        assertEquals("LOCALHOST", r.getString("bind"))
    }

    @Test fun anUnknownMethodIsRejected() {
        ShadowBinder.setCallingUid(Process.SHELL_UID)
        val r = provider.call("read", null, null)
        assertTrue(r.getString("error")!!.contains("unknown method"))
        assertNull(r.getString("token"))
    }
}
