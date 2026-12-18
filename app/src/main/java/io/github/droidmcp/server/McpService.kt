package io.github.droidmcp.server

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Foreground service hosting the MCP HTTP server. */
class McpService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val configLock = Mutex()
    private var server: McpHttpServer? = null
    @Volatile private var boundHost: String? = null
    @Volatile private var boundPort = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var destroyed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        watchNetwork()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                App.instance.prefs.serverEnabled = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                goForeground("Restarting…")
                scope.launch { applyConfig(explicit = true) }
                return START_STICKY
            }
        }
        goForeground("Starting…")
        scope.launch { applyConfig(explicit = true) }
        return START_STICKY
    }

    /**
     * Brings the listener in line with the current settings and network.
     *
     * Restarting in place, under a mutex, is what avoids the stop-then-start race for the socket:
     * the old engine is fully stopped before the new one binds. It also rebinds when the network
     * changes, so a new Tailscale address takes effect without the owner doing anything.
     */
    private suspend fun applyConfig(explicit: Boolean) = configLock.withLock {
        if (destroyed) return@withLock
        val prefs = App.instance.prefs
        val mode = prefs.bindMode
        val port = prefs.port
        val host = Net.bindHost(mode)
        if (server != null && host == boundHost && port == boundPort) {
            syncLocks(prefs.keepAwake)
            if (_state.value.running) goForeground(_state.value.message)
            return@withLock
        }
        stopServer()
        if (host == null) {
            val msg = "No Tailscale address found. Connect Tailscale or pick another network mode."
            if (explicit) fail(msg) else {
                _state.value = State(false, msg)
                goForeground(msg)
            }
            return@withLock
        }
        try {
            val app = App.instance
            val s = McpHttpServer(host, port, { prefs.token }, app.dispatcher) { app.audit.add(it) }
            s.start()
            server = s
            boundHost = host
            boundPort = port
            syncLocks(prefs.keepAwake)
            val url = "http://${if (host == "0.0.0.0") Net.clientHost(mode) else host}:$port/mcp"
            _state.value = State(true, "Listening on $url")
            goForeground("Listening on $url")
        } catch (e: Exception) {
            val msg = "Could not start server: ${e.message}"
            if (explicit) fail(msg) else {
                // A network-triggered bind can fail when the address vanishes mid-start. Stay alive
                // so the next network callback retries, instead of unregistering and never recovering.
                _state.value = State(false, msg)
                goForeground(msg)
            }
        }
    }

    private fun stopServer() {
        server?.stop()
        server = null
        boundHost = null
        boundPort = 0
        syncLocks(false)
    }

    /** Rebinds when an address appears, changes or disappears, e.g. Tailscale reconnecting. */
    private fun watchNetwork() {
        if (networkCallback != null) return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = rebindIfNeeded()
            override fun onLost(network: Network) = rebindIfNeeded()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = rebindIfNeeded()
        }
        val registered = runCatching {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(callback)
        }.isSuccess
        if (registered) networkCallback = callback
    }

    private fun rebindIfNeeded() {
        if (!App.instance.prefs.serverEnabled) return
        scope.launch {
            val host = Net.bindHost(App.instance.prefs.bindMode)
            if (host == boundHost) return@launch
            App.instance.audit.add("Network changed, rebinding: ${boundHost ?: "none"} → ${host ?: "none"}")
            applyConfig(explicit = false)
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
    private fun syncLocks(keep: Boolean) {
        if (keep && wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "droidmcp:server").apply { acquire() }
        }
        if (keep && wifiLock == null) {
            wifiLock = getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "droidmcp:wifi").apply { acquire() }
        }
        if (!keep) {
            runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
            runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
            wakeLock = null
            wifiLock = null
        }
    }

    override fun onDestroy() {
        networkCallback?.let { cb ->
            runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        scope.cancel()
        // Wait for an in-flight applyConfig, then make sure nothing restarts behind our back.
        runBlocking {
            configLock.withLock {
                destroyed = true
                stopServer()
            }
        }
        if (_state.value.running) _state.value = State(false, "Stopped")
        super.onDestroy()
    }

    data class State(val running: Boolean, val message: String)

    companion object {
        private const val NOTIF_ID = 1
        private const val ACTION_STOP = "io.github.droidmcp.STOP"
        private const val ACTION_RESTART = "io.github.droidmcp.RESTART"
        private val _state = MutableStateFlow(State(false, "Stopped"))
        val state: StateFlow<State> = _state

        fun start(ctx: Context) = ctx.startForegroundService(Intent(ctx, McpService::class.java))

        /** Applies changed settings in place, without the stop-then-start race for the port. */
        fun restart(ctx: Context) =
            ctx.startForegroundService(Intent(ctx, McpService::class.java).setAction(ACTION_RESTART))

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
