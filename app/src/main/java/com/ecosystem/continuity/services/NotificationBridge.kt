package com.ecosystem.continuity.services

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import com.ecosystem.continuity.pc.PcBridge
import com.ecosystem.continuity.pc.PcCallState
import com.ecosystem.continuity.pc.PcMessageType
import kotlinx.coroutines.flow.MutableStateFlow

/** Сповіщення, які бачив острівець на пристрої: для списку і для переходу до них. */
data class SeenNote(val key: String, val title: String, val text: String, val time: Long)

/** Дзвінок у програмі (Telegram тощо), який видно лише як сповіщення. */
data class AppCall(
    val key: String,
    val state: String,
    val caller: String,
    val answer: PendingIntent?,
    val decline: PendingIntent?,
    val open: PendingIntent?
)

/** Міст між службою сповіщень, з'єднанням з ПК і острівцем зверху екрана. */
object NotificationBridge {
    @Volatile var listener: EcosystemNotificationService? = null

    /** Android інколи від'єднує службу сповіщень і сам не повертає: просимо під'єднати знову. */
    fun ensureListening(context: Context) {
        if (listener != null) return
        if (context.packageName !in NotificationManagerCompat.getEnabledListenerPackages(context)) return
        runCatching {
            NotificationListenerService.requestRebind(ComponentName(context, EcosystemNotificationService::class.java))
        }
    }

    /** Дзвінок з програми, що триває, або null. */
    @Volatile var call: AppCall? = null
        private set
    val callFlow = MutableStateFlow<AppCall?>(null)

    /** Нове сповіщення: острівець показує його і дозволяє відкрити. */
    val lastNote = MutableStateFlow<SeenNote?>(null)
    val recent = MutableStateFlow<List<SeenNote>>(emptyList())

    fun noteCame(note: SeenNote) {
        lastNote.value = note
        recent.value = (listOf(note) + recent.value.filter { it.key != note.key }).take(6)
    }

    /** Закриває сповіщення на цьому пристрої, бо його закрили на комп'ютері. */
    fun dismiss(key: String) {
        runCatching { listener?.cancelNotification(key) }
    }

    /** Відкриває сповіщення на цьому пристрої: чат, лист. */
    fun open(key: String): Boolean {
        val intent = runCatching {
            listener?.activeNotifications?.firstOrNull { it.key == key }?.notification?.contentIntent
        }.getOrNull() ?: return false
        return send(intent)
    }

    fun send(intent: PendingIntent?): Boolean {
        intent ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val options = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                intent.send(null, 0, null, null, null, null, options.toBundle() as Bundle)
            } else intent.send()
            true
        }.getOrDefault(false)
    }

    fun callChanged(next: AppCall?) {
        call = next
        callFlow.value = next
        PcBridge.sendCall(next?.state ?: PcCallState.ENDED, next?.caller.orEmpty())
    }

    /** Комп'ютер підключився посеред дзвінка: повідомляємо про нього. */
    fun resendCall() {
        call?.let { PcBridge.sendCall(it.state, it.caller) }
    }

    /** Прийняти чи скинути дзвінок з ПК або з острівця на планшеті. */
    fun callCommand(command: String) {
        val current = call ?: return
        when (command) {
            PcMessageType.CALL_ANSWER -> send(current.answer ?: current.open)
            PcMessageType.CALL_REJECT -> send(current.decline)
        }
    }
}
