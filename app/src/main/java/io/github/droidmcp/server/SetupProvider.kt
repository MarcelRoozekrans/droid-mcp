package io.github.droidmcp.server

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import io.github.droidmcp.App

/**
 * Lets `scripts/install.sh` configure and start the server over adb.
 *
 * The script calls this with `adb shell content call`, which runs as the shell uid. A provider call
 * carries a trustworthy `Binder.getCallingUid()` on every Android version, unlike
 * `BroadcastReceiver.getSentFromUid()`, which the framework leaves as `INVALID_UID` unless the
 * sender opts in, and `am broadcast` never does. The manifest also guards the provider with
 * `android.permission.DUMP`.
 *
 * [arg] is a comma-separated list of optional `key=value` pairs: `bind` = LOCALHOST | TAILSCALE |
 * ALL, `port` = int, `start` = boolean. The result Bundle holds `token`, `port`, `bind`, or `error`.
 */
class SetupProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (method != METHOD) return error("unknown method: $method")
        if (Binder.getCallingUid() !in TRUSTED_UIDS) return error("only adb can configure the server")

        // Validate everything before storing anything, so a rejected request leaves prefs untouched.
        val args = parseArgs(arg)
        val mode = args["bind"]?.let { name ->
            BindMode.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
                ?: return error("unknown bind mode: $name")
        }
        val port = args["port"]?.let { raw ->
            raw.toIntOrNull()?.takeIf { it in 1024..65535 }
                ?: return error("port must be 1024-65535")
        }
        val start = args["start"]?.equals("true", ignoreCase = true) == true
        val ctx = context ?: return error("provider is not attached")

        val prefs = App.instance.prefs
        mode?.let { prefs.bindMode = it }
        port?.let { prefs.port = it }
        if (start) {
            prefs.serverEnabled = true
            McpService.restart(ctx)
        }

        return Bundle().apply {
            putString("token", prefs.token)
            putInt("port", prefs.port)
            putString("bind", prefs.bindMode.name)
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private fun parseArgs(arg: String?): Map<String, String> =
        arg.orEmpty().split(',').mapNotNull { part ->
            val i = part.indexOf('=')
            if (i <= 0) null else part.substring(0, i).trim().lowercase() to part.substring(i + 1).trim()
        }.toMap()

    private fun error(message: String) = Bundle().apply { putString("error", message) }

    companion object {
        const val METHOD = "configure"
        val TRUSTED_UIDS = setOf(Process.SHELL_UID, Process.ROOT_UID, Process.SYSTEM_UID)
    }
}
