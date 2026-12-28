package com.ecosystem.continuity.pc

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.ecosystem.continuity.MainActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Плитка у шторці: один дотик підключає комп'ютер, другий відключає. */
class PcTileService : TileService() {
    private val scope = MainScope()
    private var updates: Job? = null

    override fun onStartListening() {
        PcBridge.loadSaved(this)
        updates?.cancel()
        updates = scope.launch {
            combine(PcBridge.isRunning, PcBridge.isReady, PcBridge.pcName) { running, ready, name ->
                Triple(running, ready, name)
            }.collect { (running, ready, name) -> show(running, ready, name) }
        }
    }

    override fun onStopListening() {
        updates?.cancel()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun show(running: Boolean, ready: Boolean, name: String?) {
        val tile = qsTile ?: return
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (running) name ?: "Комп'ютер" else "Підключити"
        tile.subtitle = when {
            ready -> "Підключено"
            running -> "Пошук..."
            name == null -> "Додайте комп'ютер"
            else -> name
        }
        tile.updateTile()
    }

    override fun onClick() {
        if (PcBridge.isRunning.value) {
            PcBridge.disconnect(this)
            return
        }
        if (PcStore(this).load() == null) {
            openApp()
            return
        }
        try {
            PcBridge.connect(this)
        } catch (e: IllegalStateException) {
            // Android не дозволив запуск із фону: зі свого вікна можна завжди
            openApp()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            startActivityAndCollapse(intent)
        }
    }
}
