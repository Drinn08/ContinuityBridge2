package com.ecosystem.continuity.core

import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.ecosystem.continuity.CrashLog

/** Тримає міст активним у фоні та обробляє пакети з іншого пристрою. */
class ConnectionForegroundService : Service() {
    private companion object {
        const val MAX_NOTIFICATIONS = 20
        const val NOTIFICATION_ID = 1
    }

    private lateinit var notifications: BridgeNotifications
    private lateinit var connection: BridgeConnection
    private var started = false

    override fun onCreate() {
        super.onCreate()
        notifications = BridgeNotifications(this, NOTIFICATION_ID, "Continuity Bridge")

        val notification = notifications.buildStatus("Пошук пристрою екосистеми...")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: RuntimeException) {
            // Android не дозволив відновити службу у фоні: не падаємо
            CrashLog.note(this, "bridge start", e)
            stopSelf()
            return
        }
        started = true

        connection = BridgeConnection(this, notifications::showStatus, ::handlePacket)
        Bridge.attach(connection)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!started) return START_NOT_STICKY
        // Також спрацьовує при повторному натисканні кнопки, коли дозволи вже надано
        connection.start()
        return START_STICKY
    }

    private fun handlePacket(packet: EcosystemPacket) {
        Bridge.lastMessage.value = "[${packet.type}] від ${packet.senderDevice}: ${packet.body}"

        when (packet.type) {
            // Сповіщення з інших пристроїв тут не показуємо: лише власні
            PacketType.NOTIFICATION -> Unit
            PacketType.CLIPBOARD -> {
                val clip = ClipData.newPlainText("Continuity Clipboard", packet.body)
                getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            }
        }
    }

    override fun onDestroy() {
        if (started) {
            connection.stop()
            Bridge.detach()
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
