package io.github.droidmcp.server

import android.content.Context
import android.content.Intent
import io.github.droidmcp.App
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Android 14 checks the sender uid; SDK 33 keeps the DUMP-only path so the receiver can be called directly. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AdbSetupReceiverTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private val prefs = App.instance.prefs

    @Test fun anInvalidPortLeavesEverySettingAlone() {
        prefs.bindMode = BindMode.TAILSCALE
        prefs.port = 8765

        broadcast(Intent(AdbSetupReceiver.ACTION).putExtra("bind", "ALL").putExtra("port", 80))

        assertEquals(BindMode.TAILSCALE, prefs.bindMode)
        assertEquals(8765, prefs.port)
    }

    @Test fun anUnknownBindModeLeavesEverySettingAlone() {
        prefs.bindMode = BindMode.TAILSCALE
        prefs.port = 8765

        broadcast(Intent(AdbSetupReceiver.ACTION).putExtra("bind", "NOPE").putExtra("port", 9000))

        assertEquals(BindMode.TAILSCALE, prefs.bindMode)
        assertEquals(8765, prefs.port)
    }

    @Test fun validSettingsAreApplied() {
        broadcast(Intent(AdbSetupReceiver.ACTION).putExtra("bind", "localHost").putExtra("port", 9000))

        assertEquals(BindMode.LOCALHOST, prefs.bindMode)
        assertEquals(9000, prefs.port)
    }

    private fun broadcast(intent: Intent) = AdbSetupReceiver().onReceive(ctx, intent)
}
