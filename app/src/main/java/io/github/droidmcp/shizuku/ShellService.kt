package io.github.droidmcp.shizuku

import android.content.Context
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** Runs inside a separate process started by Shizuku, with shell (ADB-level) privileges. */
class ShellService() : IShellService.Stub() {

    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : this()

    override fun destroy() {
        exitProcess(0)
    }

    override fun exec(command: String, timeoutMs: Int): String {
        val process = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
        val buf = ByteArrayOutputStream()
        val reader = thread(isDaemon = true) {
            process.inputStream.use { input ->
                val chunk = ByteArray(8192)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    if (buf.size() < MAX_OUTPUT) buf.write(chunk, 0, n)
                }
            }
        }
        val finished = process.waitFor(timeoutMs.toLong().coerceIn(100, 300_000), TimeUnit.MILLISECONDS)
        if (!finished) process.destroyForcibly()
        reader.join(1000)
        val out = buf.toString(Charsets.UTF_8.name())
        val code = if (finished) process.exitValue().toString() else "timeout"
        val truncated = if (buf.size() >= MAX_OUTPUT) "\n… output truncated" else ""
        return "exit=$code\n$out$truncated"
    }

    private companion object {
        const val MAX_OUTPUT = 64 * 1024
    }
}
