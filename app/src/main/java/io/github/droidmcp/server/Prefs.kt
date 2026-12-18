package io.github.droidmcp.server

import android.content.Context
import android.util.Base64
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

enum class BindMode(val label: String) {
    LOCALHOST("This phone only (127.0.0.1)"),
    TAILSCALE("Tailscale only (100.x address)"),
    ALL("All networks (0.0.0.0) – not recommended"),
}

class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val token: String
        get() = p.getString("token", null) ?: regenerateToken()

    fun regenerateToken(): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val t = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        p.edit().putString("token", t).apply()
        return t
    }

    var port: Int
        get() = p.getInt("port", 8765)
        set(v) = p.edit().putInt("port", v).apply()

    var bindMode: BindMode
        get() = runCatching { BindMode.valueOf(p.getString("bind", null)!!) }.getOrDefault(BindMode.TAILSCALE)
        set(v) = p.edit().putString("bind", v.name).apply()

    var serverEnabled: Boolean
        get() = p.getBoolean("server_enabled", false)
        set(v) = p.edit().putBoolean("server_enabled", v).apply()

    var confirmSensitive: Boolean
        get() = p.getBoolean("confirm", true)
        set(v) = p.edit().putBoolean("confirm", v).apply()

    var sensitivePattern: String
        get() = p.getString("pattern", null) ?: DEFAULT_PATTERN
        set(v) = p.edit().putString("pattern", v).apply()

    var shellEnabled: Boolean
        get() = p.getBoolean("shell", false)
        set(v) = p.edit().putBoolean("shell", v).apply()

    var keepAwake: Boolean
        get() = p.getBoolean("keep_awake", false)
        set(v) = p.edit().putBoolean("keep_awake", v).apply()

    var startOnBoot: Boolean
        get() = p.getBoolean("boot", false)
        set(v) = p.edit().putBoolean("boot", v).apply()

    fun sensitiveRegex(): Regex = regexFor(sensitivePattern)

    companion object {
        // English + Dutch verbs for actions with real-world consequences.
        const val DEFAULT_PATTERN =
            "\\b(send|pay|buy|purchase|order|checkout|transfer|delete|call|install|uninstall|" +
                "post|publish|subscribe|verstuur|verzend|stuur|betaal|betalen|koop|kopen|bestel|" +
                "afrekenen|overmaken|verwijder|verwijderen|bel|bellen|plaats|publiceer)\\b"

        /** Compiles an owner-supplied pattern, falling back to [DEFAULT_PATTERN] when it's invalid. */
        fun regexFor(pattern: String): Regex = runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }
            .getOrElse { Regex(DEFAULT_PATTERN, RegexOption.IGNORE_CASE) }
    }
}

object Net {
    /** IPv4 addresses of all up interfaces, e.g. "wlan0 192.168.1.20", "tun0 100.101.1.2". */
    fun addresses(): List<Pair<String, String>> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { nif ->
                nif.inetAddresses.toList().filterIsInstance<Inet4Address>().map { nif.name to it.hostAddress!! }
            }
    }.getOrDefault(emptyList())

    fun tailscaleAddress(): String? = addresses().map { it.second }.firstOrNull { isCgnat(it) }

    /** True for the Tailscale CGNAT range 100.64.0.0/10. */
    internal fun isCgnat(ip: String): Boolean {
        val parts = ip.split('.').mapNotNull { it.toIntOrNull() }
        return parts.size == 4 && parts[0] == 100 && parts[1] in 64..127
    }

    fun bindHost(mode: BindMode): String? = when (mode) {
        BindMode.LOCALHOST -> "127.0.0.1"
        BindMode.ALL -> "0.0.0.0"
        BindMode.TAILSCALE -> tailscaleAddress()
    }

    /** The address a client should use to reach the server. */
    fun clientHost(mode: BindMode): String = when (mode) {
        BindMode.LOCALHOST -> "127.0.0.1"
        BindMode.TAILSCALE -> tailscaleAddress() ?: "<tailscale-ip>"
        BindMode.ALL -> addresses().firstOrNull { it.first.startsWith("wlan") }?.second
            ?: addresses().firstOrNull()?.second ?: "<phone-ip>"
    }
}
