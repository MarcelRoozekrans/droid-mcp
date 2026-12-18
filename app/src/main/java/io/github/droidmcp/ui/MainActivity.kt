package io.github.droidmcp.ui

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import io.github.droidmcp.App
import io.github.droidmcp.a11y.NotifListener
import io.github.droidmcp.a11y.PilotService
import io.github.droidmcp.server.BindMode
import io.github.droidmcp.server.McpService
import io.github.droidmcp.server.Net
import io.github.droidmcp.shizuku.ShizukuShell
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Setup and status screen. Plain Views, no extra UI libraries. */
@Suppress("UseSwitchCompatOrMaterialCode")
class MainActivity : Activity() {
    private val app get() = App.instance
    private val prefs get() = app.prefs
    private val scope = MainScope()

    private lateinit var root: LinearLayout
    private lateinit var a11yStatus: TextView
    private lateinit var notifStatus: TextView
    private lateinit var postStatus: TextView
    private lateinit var batteryStatus: TextView
    private lateinit var shizukuStatus: TextView
    private lateinit var serverSwitch: Switch
    private lateinit var serverStatus: TextView
    private lateinit var tokenView: TextView
    private lateinit var addressesView: TextView
    private lateinit var auditView: TextView
    private var tokenVisible = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(24)) }
        val scroll = ScrollView(this).apply { addView(root) }
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(scroll)
        build()
    }

    private fun build() {
        title("Droid MCP")
        note("Lets an AI assistant control this phone over the Model Context Protocol. Grant the items below, then start the server.")

        section("1 · Permissions")
        a11yStatus = statusRow("Accessibility service (required)", "Open settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        note("If the switch is greyed out (“restricted setting”): App info › ⋮ › Allow restricted settings, then try again.")
        postStatus = statusRow("Notifications (for confirmations)", "Allow") {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            else startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
        notifStatus = statusRow("Notification access (optional)", "Open settings") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        batteryStatus = statusRow("Battery: unrestricted (recommended)", "Fix") {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        shizukuStatus = statusRow("Shizuku (optional power tools)", "Grant") {
            if (ShizukuShell.status() == ShizukuShell.Status.NOT_RUNNING) {
                Toast.makeText(this, "Install and start Shizuku first (shizuku.rikka.app)", Toast.LENGTH_LONG).show()
            } else ShizukuShell.requestPermission()
        }

        section("2 · Server")
        serverSwitch = Switch(this).apply {
            text = "Run MCP server"
            textSize = 16f
            isChecked = prefs.serverEnabled
            setOnCheckedChangeListener { _, on ->
                prefs.serverEnabled = on
                if (on) McpService.start(this@MainActivity) else McpService.stop(this@MainActivity)
            }
        }
        root.addView(serverSwitch, lp(top = 4))
        serverStatus = text("", 13f).also { it.setTextColor(0xFF607D8B.toInt()) }

        label("Network")
        val group = RadioGroup(this)
        BindMode.entries.forEach { m ->
            group.addView(RadioButton(this).apply {
                id = View.generateViewId(); text = m.label; tag = m; isChecked = prefs.bindMode == m
            })
        }
        group.setOnCheckedChangeListener { g, id ->
            prefs.bindMode = g.findViewById<RadioButton>(id).tag as BindMode
            restartIfRunning(); refresh()
        }
        root.addView(group)

        label("Port")
        val port = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER; setText(prefs.port.toString())
            setOnFocusChangeListener { _, has ->
                if (!has) text.toString().toIntOrNull()?.takeIf { it in 1024..65535 && it != prefs.port }?.let {
                    prefs.port = it; restartIfRunning(); refresh()
                }
            }
        }
        root.addView(port, lp())
        addressesView = text("", 13f)

        label("Access token")
        tokenView = text("", 14f).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true) }
        buttons(
            "Show/hide" to { tokenVisible = !tokenVisible; refresh() },
            "Copy client config" to { copyConfig() },
            "New token" to {
                prefs.regenerateToken(); restartIfRunning(); refresh()
                Toast.makeText(this, "New token. Update your MCP clients.", Toast.LENGTH_SHORT).show()
            },
        )

        section("3 · Safety")
        switch("Ask me before sensitive actions", prefs.confirmSensitive) { prefs.confirmSensitive = it }
        note("Taps on elements matching this pattern (and shell commands, calls, SMS) need your OK in a notification:")
        root.addView(EditText(this).apply {
            setText(prefs.sensitivePattern); textSize = 12f; typeface = Typeface.MONOSPACE
            setOnFocusChangeListener { _, has -> if (!has) prefs.sensitivePattern = text.toString().ifBlank { prefs.sensitivePattern } }
        }, lp())
        switch("Enable shell tool (needs Shizuku)", prefs.shellEnabled) { prefs.shellEnabled = it }
        switch("Keep CPU & Wi-Fi awake while serving", prefs.keepAwake) { prefs.keepAwake = it; restartIfRunning() }
        switch("Start server after reboot", prefs.startOnBoot) { prefs.startOnBoot = it }

        section("4 · Activity")
        buttons("Clear log" to { app.audit.clear() })
        auditView = text("", 12f).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true) }

        scope.launch { McpService.state.collectLatest { refresh() } }
        scope.launch { app.audit.tail.collectLatest { lines -> auditView.text = lines.take(60).joinToString("\n").ifEmpty { "No activity yet" } } }
        scope.launch { while (isActive) { refresh(); delay(2000) } } // permissions change outside the app
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun refresh() {
        if (!::auditView.isInitialized) return
        setStatus(a11yStatus, PilotService.instance != null || isA11yEnabled())
        setStatus(notifStatus, NotifListener.instance != null)
        setStatus(postStatus, getSystemService(NotificationManager::class.java).areNotificationsEnabled())
        setStatus(batteryStatus, getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))
        val sh = ShizukuShell.status()
        shizukuStatus.text = sh.label
        shizukuStatus.setTextColor(if (sh == ShizukuShell.Status.READY) GOOD else NEUTRAL)

        val st = McpService.state.value
        serverStatus.text = st.message
        if (serverSwitch.isChecked != prefs.serverEnabled) serverSwitch.isChecked = prefs.serverEnabled

        val addrs = Net.addresses()
        addressesView.text = "Phone addresses: " + (addrs.joinToString(", ") { "${it.first} ${it.second}" }.ifEmpty { "none" }) +
            "\nClient URL: ${clientUrl()}"
        tokenView.text = if (tokenVisible) prefs.token else "•".repeat(24)
    }

    private fun clientUrl() = "http://${Net.clientHost(prefs.bindMode)}:${prefs.port}/mcp"

    private fun copyConfig() {
        val url = clientUrl(); val t = prefs.token
        val text = """
            # Claude Code
            claude mcp add --transport http android $url --header "Authorization: Bearer $t"

            # JSON (Claude Desktop / Cursor / other clients with HTTP support)
            {"mcpServers":{"android":{"type":"http","url":"$url","headers":{"Authorization":"Bearer $t"}}}}
        """.trimIndent()
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("MCP config", text))
        Toast.makeText(this, "Copied (contains your token)", Toast.LENGTH_SHORT).show()
    }

    private fun restartIfRunning() {
        if (prefs.serverEnabled) {
            McpService.stop(this)
            root.postDelayed({ McpService.start(this) }, 600)
        }
    }

    private fun isA11yEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, PilotService::class.java).flattenToString()
        return enabled.split(':').any { it.equals(me, ignoreCase = true) }
    }

    // ---- tiny view helpers -------------------------------------------------------------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(top) }

    private fun text(s: String, size: Float) = TextView(this).apply { text = s; textSize = size }.also { root.addView(it, lp(top = 2)) }
    private fun title(s: String) = text(s, 24f).apply { typeface = Typeface.DEFAULT_BOLD }
    private fun section(s: String) = text(s, 18f).apply { typeface = Typeface.DEFAULT_BOLD; (layoutParams as LinearLayout.LayoutParams).topMargin = dp(20) }
    private fun label(s: String) = text(s, 14f).apply { typeface = Typeface.DEFAULT_BOLD; (layoutParams as LinearLayout.LayoutParams).topMargin = dp(10) }
    private fun note(s: String) = text(s, 13f).apply { setTextColor(NEUTRAL) }

    private fun statusRow(name: String, action: String, onClick: () -> Unit): TextView {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply { text = name; textSize = 15f })
        val status = TextView(this).apply { textSize = 13f }
        col.addView(status)
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Button(this).apply { text = action; isAllCaps = false; setOnClickListener { onClick() } })
        root.addView(row, lp(top = 6))
        return status
    }

    private fun setStatus(v: TextView, ok: Boolean) {
        v.text = if (ok) "✓ Granted" else "✗ Not granted"
        v.setTextColor(if (ok) GOOD else BAD)
    }

    private fun switch(name: String, value: Boolean, onChange: (Boolean) -> Unit) {
        root.addView(Switch(this).apply {
            text = name; isChecked = value; setOnCheckedChangeListener { _, on -> onChange(on) }
        }, lp(top = 8))
    }

    private fun buttons(vararg items: Pair<String, () -> Unit>) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        items.forEach { (name, fn) -> row.addView(Button(this).apply { text = name; isAllCaps = false; setOnClickListener { fn() } }) }
        root.addView(row, lp(top = 4))
    }

    private companion object {
        const val GOOD = 0xFF2E7D32.toInt()
        const val BAD = 0xFFC62828.toInt()
        const val NEUTRAL = 0xFF607D8B.toInt()
    }
}
