package io.github.droidmcp.server

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.droidmcp.App

/**
 * Lets `scripts/install.sh` configure and start the server over adb.
 *
 * The receiver is exported but guarded by [android.permission.DUMP], which only the adb shell (and the
 * system) holds. Other apps cannot send this broadcast, and so cannot read the token through it.
 *
 * Extras (all optional): `bind` = LOCALHOST | TAILSCALE | ALL, `port` = int, `start` = boolean.
 * The ordered-broadcast result data is `token=<token> port=<port> bind=<mode>`.
 */
class AdbSetupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val prefs = App.instance.prefs

        intent.getStringExtra("bind")?.let { name ->
            val mode = BindMode.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
            if (mode == null) return fail("unknown bind mode: $name")
            prefs.bindMode = mode
        }
        if (intent.hasExtra("port")) {
            val port = intent.getIntExtra("port", -1)
            if (port !in 1024..65535) return fail("port must be 1024-65535")
            prefs.port = port
        }
        if (intent.getBooleanExtra("start", false)) {
            prefs.serverEnabled = true
            McpService.stop(context)
            McpService.start(context)
        }

        resultCode = Activity.RESULT_OK
        resultData = "token=${prefs.token} port=${prefs.port} bind=${prefs.bindMode.name}"
    }

    private fun fail(message: String) {
        resultCode = Activity.RESULT_CANCELED
        resultData = "error=$message"
    }

    companion object {
        const val ACTION = "io.github.droidmcp.ADB_SETUP"
    }
}
