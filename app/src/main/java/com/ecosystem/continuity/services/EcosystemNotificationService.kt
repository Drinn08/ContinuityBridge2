package com.ecosystem.continuity.services

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.ecosystem.continuity.core.Bridge
import com.ecosystem.continuity.core.PacketType
import com.ecosystem.continuity.pc.PcBridge

/** Надсилає нові сповіщення цього пристрою на комп'ютер та інший телефон. */
class EcosystemNotificationService : NotificationListenerService() {
    /** Останній текст за ключем сповіщення: програми часто оновлюють їх без змін. */
    private val lastTexts = mutableMapOf<String, String>()

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Пропускаємо постійні індикатори та власні сповіщення (захист від зациклення)
        if (sbn == null || sbn.isOngoing || sbn.packageName == packageName) return

        // Зведення групи дублює окремі сповіщення
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return

        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (text.isBlank()) return

        if (lastTexts.put(sbn.key, "$title\n$text") == "$title\n$text") return

        val fullTitle = "${appName(sbn.packageName)} • $title"
        Bridge.send(PacketType.NOTIFICATION, text, title = fullTitle)
        PcBridge.sendNotification(fullTitle, text)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn?.key?.let { lastTexts.remove(it) }
    }

    /** Зрозуміла назва програми, наприклад Telegram або Gmail. */
    private fun appName(packageName: String): String = runCatching {
        val info = packageManager.getApplicationInfo(packageName, 0)
        packageManager.getApplicationLabel(info).toString()
    }.getOrDefault(packageName)
}
