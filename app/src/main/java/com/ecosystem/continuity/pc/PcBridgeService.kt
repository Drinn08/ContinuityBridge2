package com.ecosystem.continuity.pc

import android.app.Notification
import com.ecosystem.continuity.CrashLog
import com.ecosystem.continuity.overlay.TabletOverlay
import com.ecosystem.continuity.services.NotificationBridge
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import com.ecosystem.continuity.core.BridgeNotifications

/** Тримає з'єднання з комп'ютером активним у фоні. */
class PcBridgeService : Service() {
    companion object {
        const val EXTRA_PAIR_ADDRESS = "pair_address"
        private const val ACTION_DISCONNECT = "com.ecosystem.continuity.DISCONNECT_PC"
        private const val NOTIFICATION_ID = 2
        private const val OFF_NOTIFICATION_ID = 3
        private const val TITLE = "Зв'язок з комп'ютером"
    }

    private lateinit var notifications: BridgeNotifications
    private lateinit var offNotification: BridgeNotifications
    private lateinit var connection: PcConnection
    private lateinit var calls: CallMonitor

    /** Заряд: відсотки й чи заряджається. */
    @Volatile private var battery: Pair<Int, Boolean>? = null

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level < 0 || scale <= 0) return
            val now = Pair(level * 100 / scale, intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
            if (now == battery) return
            battery = now
            sendBattery()
        }
    }

    /** З'явилася інша мережа: не чекаємо паузи, а пробуємо одразу. */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = connection.retryNow()
    }

    /** Екран увімкнули: людина поруч, тож шукаємо комп'ютер одразу, а не після довгої паузи. */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!PcBridge.isReady.value) connection.retryNow()
        }
    }

    private val clipWatcher by lazy { ClipWatcher(this) }

    /** Android дозволив працювати у фоні. Інакше служба зупиняється, нічого не встигнувши створити. */
    private var started = false

    override fun onCreate() {
        super.onCreate()
        notifications = BridgeNotifications(this, NOTIFICATION_ID, TITLE)
        offNotification = BridgeNotifications(this, OFF_NOTIFICATION_ID, TITLE)
        val notification = notifications.buildStatus("Пошук комп'ютера...", actions())
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: RuntimeException) {
            // Android заборонив запуск у фоні: не падаємо, а лишаємо кнопку, яка поверне зв'язок одним дотиком
            CrashLog.note(this, "service start", e)
            offNotification.showStatus("Android зупинив зв'язок з комп'ютером", listOf(action("Підключити", connectIntent())), ongoing = false)
            stopSelf()
            return
        }
        started = true
        offNotification.hide()
        clipWatcher.start()

        calls = CallMonitor(this) { state, caller -> connection.sendCall(state, caller) }
        connection = PcConnection(
            this,
            onNotice = { notifications.showStatus(it, actions()) },
            onReady = {
                NotificationBridge.ensureListening(this)
                calls.resend()
                NotificationBridge.resendCall()
                connection.sendUnsent()
                sendBattery()
                connection.sendCrashes()
            },
            onCallCommand = ::handleCallCommand
        )
        calls.start()
        TabletOverlay.sync(this)
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        registerReceiver(screenReceiver, IntentFilter(Intent.ACTION_SCREEN_ON))
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback)
        PcBridge.attach(connection, ::appOpened)
        PeerLink.start(this)
    }

    private fun sendBattery() {
        battery?.let { (percent, charging) ->
            connection.sendBattery(percent, charging)
            PeerLink.sendBattery(percent, charging)
        }
    }

    /** Кнопки сповіщення: відключити, а якщо Tailscale не ввімкнувся сам, то й відкрити його. */
    private fun actions(): List<Notification.Action> {
        val actions = mutableListOf<Notification.Action>()
        val tailscale = if (PcBridge.problem.value == PcProblem.TAILSCALE_OFF) Tailscale.openIntent(this) else null
        if (tailscale != null) {
            actions += action(
                "Увімкнути Tailscale",
                PendingIntent.getActivity(this, 1, tailscale, PendingIntent.FLAG_IMMUTABLE)
            )
        }
        val disconnect = Intent(this, PcBridgeService::class.java).setAction(ACTION_DISCONNECT)
        actions += action("Відключити", PendingIntent.getService(this, 2, disconnect, PendingIntent.FLAG_IMMUTABLE))
        return actions
    }

    private fun action(title: String, intent: PendingIntent): Notification.Action =
        Notification.Action.Builder(null, title, intent).build()

    private fun handleCallCommand(command: String) {
        // Дзвінок у Telegram чи іншій програмі (планшет): керуємо через його сповіщення
        if (NotificationBridge.call != null) { NotificationBridge.callCommand(command); return }
        when (command) {
            PcMessageType.CALL_ANSWER -> calls.answer()
            PcMessageType.CALL_REJECT -> calls.hangUp()
            PcMessageType.CALL_SILENCE -> calls.silence()
        }
    }

    private fun connectIntent(): PendingIntent = PendingIntent.getForegroundService(
        this, 3, Intent(this, PcBridgeService::class.java), PendingIntent.FLAG_IMMUTABLE
    )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!started) return START_NOT_STICKY
        if (intent?.action == ACTION_DISCONNECT) {
            PcBridge.remember(this, false)
            // Лишаємо звичайне сповіщення, щоб так само одним дотиком підключитися знову
            offNotification.showStatus(PcBridge.STATUS_OFF, listOf(action("Підключити", connectIntent())), ongoing = false)
            stopSelf()
            return START_NOT_STICKY
        }
        PcBridge.remember(this, true)
        val address = intent?.getStringExtra(EXTRA_PAIR_ADDRESS)
        if (address != null) connection.pair(address) else connection.start()
        return START_STICKY
    }

    override fun onDestroy() {
        if (!started) {
            super.onDestroy()
            return
        }
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback)
        unregisterReceiver(batteryReceiver)
        PeerLink.stop()
        unregisterReceiver(screenReceiver)
        calls.stop()
        TabletOverlay.shutdown()
        clipWatcher.stop()
        connection.stop()
        PcBridge.detach()
        super.onDestroy()
    }

    /** Екран застосунку відкрили. */
    fun appOpened() {
        clipWatcher.appOpened()
        if (!PcBridge.isReady.value) connection.retryNow()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
