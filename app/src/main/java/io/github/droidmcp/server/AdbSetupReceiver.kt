package io.github.droidmcp.server

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import io.github.droidmcp.App

/**
 * Lets `scripts/install.sh` configure and start the server over adb.
 *
 * The receiver is exported but guarded by [android.permission.DUMP]. That permission is
 * `signature|privileged|development`, so the adb shell holds it and so does any app a user explicitly
 * grants it to; it is not shell-only. From Android 14 the sender uid is checked as well, so an app
 * holding DUMP can't read the token. On older versions the DUMP guard is the only boundary.
 *
 * Extras (all optional): `bind` = LOCALHOST | TAILSCALE | ALL, `port` = int, `start` = boolean.
 * The ordered-broadcast result data is `token=<token> port=<port> bind=<mode>`.
 */
class AdbSetupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        if (!isFromAdb()) return fail("this broadcast is only accepted from adb")

        // Validate everything before storing anything, so a rejected request leaves prefs untouched.
        val mode = intent.getStringExtra("bind")?.let { name ->
            BindMode.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
                ?: return fail("unknown bind mode: $name")
        }
        val port = if (intent.hasExtra("port")) {
            intent.getIntExtra("port", -1).takeIf { it in 1024..65535 }
                ?: return fail("port must be 1024-65535")
        } else null

        val prefs = App.instance.prefs
        mode?.let { prefs.bindMode = it }
        port?.let { prefs.port = it }
        if (intent.getBooleanExtra("start", false)) {
            prefs.serverEnabled = true
            McpService.restart(context)
        }

        if (isOrderedBroadcast) {
            resultCode = Activity.RESULT_OK
            resultData = "token=${prefs.token} port=${prefs.port} bind=${prefs.bindMode.name}"
        }
    }

    /** Android 14+ reports the sender; older releases rely on the DUMP permission alone. */
    private fun isFromAdb(): Boolean {
        if (Build.VERSION.SDK_INT < 34) return true
        return getSentFromUid() in setOf(Process.SHELL_UID, Process.ROOT_UID, Process.SYSTEM_UID)
    }

    private fun fail(message: String) {
        if (isOrderedBroadcast) {
            resultCode = Activity.RESULT_CANCELED
            resultData = "error=$message"
        }
    }

    companion object {
        const val ACTION = "io.github.droidmcp.ADB_SETUP"
    }
}
