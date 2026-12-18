package io.github.droidmcp.a11y

import android.service.notification.NotificationListenerService

/** Gives read/dismiss access to notifications (granted under Settings › Notification access). */
class NotifListener : NotificationListenerService() {
    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { if (instance === this) instance = null }

    companion object {
        @Volatile var instance: NotifListener? = null; private set
    }
}
