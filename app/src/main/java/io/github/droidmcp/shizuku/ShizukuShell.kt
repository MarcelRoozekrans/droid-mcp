package io.github.droidmcp.shizuku

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import io.github.droidmcp.BuildConfig
import io.github.droidmcp.mcp.ToolError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku

/** Optional ADB-level powers via Shizuku (https://shizuku.rikka.app). */
object ShizukuShell {
    enum class Status(val label: String) {
        NOT_RUNNING("Not running"),
        NO_PERMISSION("Running – permission needed"),
        READY("Ready"),
    }

    private const val REQUEST_CODE = 4242
    @Volatile private var service: IShellService? = null
    @Volatile private var waiting: CompletableDeferred<IShellService>? = null

    private val args by lazy {
        Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, ShellService::class.java.name))
            .daemon(false)
            .processNameSuffix("shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder == null || !binder.pingBinder()) return
            val s = IShellService.Stub.asInterface(binder)
            service = s
            waiting?.complete(s)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    fun init() {
        Shizuku.addBinderDeadListener { service = null }
    }

    fun status(): Status = when {
        !runCatching { Shizuku.pingBinder() }.getOrDefault(false) -> Status.NOT_RUNNING
        Shizuku.isPreV11() -> Status.NOT_RUNNING
        Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> Status.NO_PERMISSION
        else -> Status.READY
    }

    fun isReady() = status() == Status.READY

    fun requestPermission() {
        if (status() == Status.NO_PERMISSION) Shizuku.requestPermission(REQUEST_CODE)
    }

    private suspend fun shell(): IShellService {
        service?.takeIf { it.asBinder().pingBinder() }?.let { return it }
        when (status()) {
            Status.NOT_RUNNING -> throw ToolError("Shizuku is not running on the phone. Start it in the Shizuku app.")
            Status.NO_PERMISSION -> throw ToolError("Droid MCP has no Shizuku permission. Grant it in the Droid MCP app.")
            Status.READY -> Unit
        }
        val d = CompletableDeferred<IShellService>()
        waiting = d
        withContext(Dispatchers.Main) { Shizuku.bindUserService(args, connection) }
        return try {
            withTimeout(10_000) { d.await() }
        } catch (e: Exception) {
            throw ToolError("Could not start the Shizuku shell service: ${e.message}")
        }
    }

    suspend fun exec(command: String, timeoutMs: Int = 15_000): String = withContext(Dispatchers.IO) {
        shell().exec(command, timeoutMs)
    }
}
