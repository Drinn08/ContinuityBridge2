package com.ecosystem.continuity.core

import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Тримає міст активним у фоні та обробляє пакети з іншого пристрою. */
class ConnectionForegroundService : Service() {
    private companion object {
        const val MAX_NOTIFICATIONS = 20
        const val NOTIFICATION_ID = 1
    }

    private lateinit var notifications: BridgeNotifications
    private lateinit var connection: BridgeConnection

    override fun onCreate() {
        super.onCreate()
        notifications = BridgeNotifications(this, NOTIFICATION_ID, "Continuity Bridge")

        val notification = notifications.buildStatus("Пошук пристрою екосистеми...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        connection = BridgeConnection(this, notifications::showStatus, ::handlePacket)
        Bridge.attach(connection)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Також спрацьовує при повторному натисканні кнопки, коли дозволи вже надано
        connection.start()
        return START_STICKY
    }

    private fun handlePacket(packet: EcosystemPacket) {
        Bridge.lastMessage.value = "[${packet.type}] від ${packet.senderDevice}: ${packet.body}"

        when (packet.type) {
            PacketType.NOTIFICATION -> {
                Bridge.notifications.value =
                    (listOf(packet) + Bridge.notifications.value).take(MAX_NOTIFICATIONS)
                notifications.showMirrored(packet)
            }
            PacketType.CLIPBOARD -> {
                val clip = ClipData.newPlainText("Continuity Clipboard", packet.body)
                getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            }
        }
    }

    override fun onDestroy() {
        connection.stop()
        Bridge.detach()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
