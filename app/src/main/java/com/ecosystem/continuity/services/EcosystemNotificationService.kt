package com.ecosystem.continuity.services

import android.app.Notification
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.ecosystem.continuity.core.ConnectionForegroundService
import com.ecosystem.continuity.core.EcosystemPacket

class EcosystemNotificationService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) return

        // Ігноруємо постійні системні індикатори та сповіщення нашого власного додатка (захист від зациклення)
        if (sbn.isOngoing || sbn.packageName == packageName) return

        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""

        if (text.isBlank()) return

        // Отримуємо зрозумілу назву програми (наприклад, Telegram або Gmail)
        val appName = runCatching {
            val appInfo = packageManager.getApplicationInfo(sbn.packageName, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        }.getOrDefault(sbn.packageName)

        val packet = EcosystemPacket(
            type = "NOTIFICATION",
            senderDevice = Build.MODEL,
            title = "$appName • $title",
            body = text,
            extraData = sbn.packageName
        )

        ConnectionForegroundService.sendPacket(packet)
    }
}