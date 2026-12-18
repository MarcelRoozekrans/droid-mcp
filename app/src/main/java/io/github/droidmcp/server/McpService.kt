package io.github.droidmcp.server

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import io.github.droidmcp.App
import io.github.droidmcp.R
import io.github.droidmcp.mcp.McpHttpServer
import io.github.droidmcp.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Foreground service hosting the MCP HTTP server. */
class McpService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: McpHttpServer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            App.instance.prefs.serverEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        goForeground("Starting…")
        if (server == null) startServer()
        return START_STICKY
    }

    private fun startServer() {
        val app = App.instance
        val prefs = app.prefs
        val host = Net.bindHost(prefs.bindMode)
        if (host == null) {
            fail("No Tailscale address found. Connect Tailscale or pick another network mode.")
            return
        }
        val port = prefs.port
        scope.launch {
            try {
                val s = McpHttpServer(host, port, { prefs.token }, app.dispatcher) { app.audit.add(it) }
                s.start()
                server = s
                if (prefs.keepAwake) acquireLocks()
                val url = "http://${if (host == "0.0.0.0") Net.clientHost(prefs.bindMode) else host}:$port/mcp"
                _state.value = State(true, "Listening on $url")
                goForeground("Listening on $url")
            } catch (e: Exception) {
                fail("Could not start server: ${e.message}")
            }
        }
    }

    private fun fail(msg: String) {
        _state.value = State(false, msg)
        App.instance.audit.add(msg)
        stopSelf()
    }

    private fun goForeground(text: String) {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, McpService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, Notifications.CH_SERVER)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Droid MCP is active")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "droidmcp:server").apply { acquire() }
        wifiLock = getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "droidmcp:wifi").apply { acquire() }
    }

    override fun onDestroy() {
        server?.stop()
        server = null
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        scope.cancel()
        if (_state.value.running) _state.value = State(false, "Stopped")
        super.onDestroy()
    }

    data class State(val running: Boolean, val message: String)

    companion object {
        private const val NOTIF_ID = 1
        private const val ACTION_STOP = "io.github.droidmcp.STOP"
        private val _state = MutableStateFlow(State(false, "Stopped"))
        val state: StateFlow<State> = _state

        fun start(ctx: Context) = ctx.startForegroundService(Intent(ctx, McpService::class.java))
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, McpService::class.java))
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = App.instance.prefs
        if (prefs.startOnBoot && prefs.serverEnabled) McpService.start(context)
    }
}
