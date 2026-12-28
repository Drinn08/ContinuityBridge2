package com.ecosystem.continuity.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import kotlin.random.Random

/** Сповіщення застосунку: постійне зі станом мосту та копії з іншого пристрою. */
class BridgeNotifications(
    private val context: Context,
    private val statusId: Int,
    private val title: String
) {
    private companion object {
        const val STATUS_CHANNEL = "continuity_channel"
        const val MIRROR_CHANNEL = "continuity_mirror_channel"
    }

    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            NotificationChannel(
                STATUS_CHANNEL, "Continuity Background Link", NotificationManager.IMPORTANCE_LOW
            )
        )
        manager.createNotificationChannel(
            NotificationChannel(
                MIRROR_CHANNEL, "Сповіщення з іншого пристрою", NotificationManager.IMPORTANCE_HIGH
            )
        )
    }

    fun buildStatus(
        text: String, actions: List<Notification.Action> = emptyList(), ongoing: Boolean = true
    ): Notification =
        Notification.Builder(context, STATUS_CHANNEL)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .apply { actions.forEach { addAction(it) } }
            .build()

    fun showStatus(text: String): Unit = showStatus(text, emptyList())

    fun showStatus(text: String, actions: List<Notification.Action>, ongoing: Boolean = true): Unit =
        manager.notify(statusId, buildStatus(text, actions, ongoing))

    fun hide() = manager.cancel(statusId)

    fun showMirrored(packet: EcosystemPacket) {
        val notification = Notification.Builder(context, MIRROR_CHANNEL)
            .setContentTitle("[${packet.senderDevice}] ${packet.title}")
            .setContentText(packet.body)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setAutoCancel(true)
            .build()
        manager.notify(Random.nextInt(100, 99999), notification)
    }
}
