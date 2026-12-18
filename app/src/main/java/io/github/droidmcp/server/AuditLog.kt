package io.github.droidmcp.server

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Records every tool call: an in-memory tail for the UI plus a rotating file on the device. */
class AuditLog(ctx: Context) {
    private val file = File(ctx.filesDir, "audit.log")
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val entries = ArrayDeque<String>()
    private val _tail = MutableStateFlow<List<String>>(emptyList())
    val tail: StateFlow<List<String>> = _tail

    @Synchronized
    fun add(line: String) {
        val entry = "${fmt.format(Date())}  $line"
        entries.addFirst(entry)
        while (entries.size > 200) entries.removeLast()
        _tail.value = entries.toList()
        runCatching {
            if (file.length() > 1_000_000) file.renameTo(File(file.parentFile, "audit.1.log"))
            file.appendText(entry + "\n")
        }
    }

    @Synchronized
    fun clear() {
        entries.clear(); _tail.value = emptyList()
        runCatching { file.delete() }
    }
}
