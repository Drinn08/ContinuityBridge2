package com.ecosystem.continuity.services

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.ecosystem.continuity.core.Bridge
import com.ecosystem.continuity.core.PacketType

/** Надсилає нові сповіщення цього пристрою на інший. */
class EcosystemNotificationService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Пропускаємо постійні індикатори та власні сповіщення (захист від зациклення)
        if (sbn == null || sbn.isOngoing || sbn.packageName == packageName) return

        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (text.isBlank()) return

        Bridge.send(PacketType.NOTIFICATION, text, title = "${appName(sbn.packageName)} • $title")
    }

    /** Зрозуміла назва програми, наприклад Telegram або Gmail. */
    private fun appName(packageName: String): String = runCatching {
        val info = packageManager.getApplicationInfo(packageName, 0)
        packageManager.getApplicationLabel(info).toString()
    }.getOrDefault(packageName)
}
