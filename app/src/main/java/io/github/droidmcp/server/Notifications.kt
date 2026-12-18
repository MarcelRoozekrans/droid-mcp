package io.github.droidmcp.server

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

object Notifications {
    const val CH_SERVER = "server"
    const val CH_CONFIRM = "confirm"

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVER, "MCP server", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while the MCP server is running"
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_CONFIRM, "Action confirmations", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Asks you to allow sensitive actions requested by the AI"
                enableVibration(true)
            },
        )
    }
}
