package com.ecosystem.continuity.services

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.ecosystem.continuity.core.Bridge
import com.ecosystem.continuity.core.PacketType
import com.ecosystem.continuity.pc.PcBridge
import com.ecosystem.continuity.pc.PcCallState

/** Надсилає нові сповіщення цього пристрою на комп'ютер та інший телефон. */
class EcosystemNotificationService : NotificationListenerService() {
    private companion object {
        /** Звичайні дзвінки веде CallMonitor, а тут лише дзвінки програм. */
        val DIALERS = setOf(
            "com.android.server.telecom", "com.google.android.dialer", "com.android.dialer",
            "com.samsung.android.incallui", "com.android.incallui"
        )
        val ANSWER_WORDS = listOf("answer", "accept", "відповіс", "прийня", "ответ", "принять")
        val DECLINE_WORDS = listOf(
            "decline", "reject", "hang", "end call", "відхил", "скинут", "завершит", "завершити", "покласти", "отклон", "сбросить"
        )
    }

    /** Останній текст за ключем сповіщення: програми часто оновлюють їх без змін. */
    private val lastTexts = mutableMapOf<String, String>()

    override fun onListenerConnected() { NotificationBridge.listener = this }

    override fun onListenerDisconnected() {
        if (NotificationBridge.listener !== this) return
        NotificationBridge.listener = null
        // Кінця дзвінка ми вже не побачимо: краще прибрати його, ніж показувати вічно
        if (NotificationBridge.call != null) NotificationBridge.callChanged(null)
        NotificationBridge.ensureListening(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Дзвінки в програмах (Telegram) видно лише як сповіщення: передаємо їх окремо
        if (sbn != null && sbn.packageName != packageName &&
            sbn.notification.category == Notification.CATEGORY_CALL && sbn.packageName !in DIALERS
        ) {
            handleCall(sbn)
            return
        }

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
        PcBridge.sendNotification(fullTitle, text, sbn.key)
        NotificationBridge.noteCame(SeenNote(sbn.key, fullTitle, text, System.currentTimeMillis()))
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn?.key?.let { lastTexts.remove(it) }
        if (sbn != null && NotificationBridge.call?.key == sbn.key) NotificationBridge.callChanged(null)
    }

    /** Дзвінок програми: вхідний чи вже розмова; кнопки беремо з самого сповіщення. */
    private fun handleCall(sbn: StatusBarNotification) {
        val n = sbn.notification
        val caller = n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val actions = n.actions.orEmpty()
        fun find(words: List<String>) = actions.firstOrNull { a ->
            a.title?.toString()?.lowercase()?.let { t -> words.any { t.contains(it) } } == true
        }?.actionIntent
        var answer = find(ANSWER_WORDS)
        var decline = find(DECLINE_WORDS)
        val ringing = answer != null || n.fullScreenIntent != null
        // Telegram: спершу «відхилити», потім «прийняти»
        if (ringing && answer == null && decline == null && actions.size == 2) {
            decline = actions[0].actionIntent
            answer = actions[1].actionIntent
        }
        if (!ringing && decline == null && actions.isNotEmpty()) decline = actions.last().actionIntent
        NotificationBridge.callChanged(
            AppCall(sbn.key, if (ringing) PcCallState.RINGING else PcCallState.ACTIVE, caller, answer, decline, n.contentIntent)
        )
    }

    /** Зрозуміла назва програми, наприклад Telegram або Gmail. */
    private fun appName(packageName: String): String = runCatching {
        val info = packageManager.getApplicationInfo(packageName, 0)
        packageManager.getApplicationLabel(info).toString()
    }.getOrDefault(packageName)
}
