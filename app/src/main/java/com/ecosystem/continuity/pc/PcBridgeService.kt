package com.ecosystem.continuity.pc

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.ecosystem.continuity.core.BridgeNotifications

/** Тримає з'єднання з комп'ютером активним у фоні. */
class PcBridgeService : Service() {
    companion object {
        const val EXTRA_PAIR_ADDRESS = "pair_address"
        private const val NOTIFICATION_ID = 2
    }

    private lateinit var notifications: BridgeNotifications
    private lateinit var connection: PcConnection

    override fun onCreate() {
        super.onCreate()
        notifications = BridgeNotifications(this, NOTIFICATION_ID, "Зв'язок з комп'ютером")

        val notification = notifications.buildStatus("Пошук комп'ютера...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        connection = PcConnection(this, notifications::showStatus)
        PcBridge.attach(connection)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val address = intent?.getStringExtra(EXTRA_PAIR_ADDRESS)
        if (address != null) connection.pair(address) else connection.start()
        return START_STICKY
    }

    override fun onDestroy() {
        connection.stop()
        PcBridge.detach()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
