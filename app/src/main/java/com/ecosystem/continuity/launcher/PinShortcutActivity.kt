package com.ecosystem.continuity.launcher

import android.app.Activity
import android.content.Context
import android.content.pm.LauncherApps
import android.os.Bundle
import androidx.compose.runtime.mutableStateListOf

/** Закріплений ярлик (наприклад, веб-сторінка з Chrome): пакет програми, номер ярлика й підпис. */
internal data class Pin(val pkg: String, val id: String, val label: String)

internal object PinStore {
    val pins = mutableStateListOf<Pin>()
    private var loaded = false

    fun load(c: Context) {
        if (loaded) return
        loaded = true
        val raw = c.getSharedPreferences("launcher", Context.MODE_PRIVATE).getString("pins", "") ?: ""
        raw.split('\n').mapNotNull { line -> line.split('\t').takeIf { it.size == 3 }?.let { Pin(it[0], it[1], it[2]) } }.let { pins.addAll(it) }
    }

    private fun save(c: Context) {
        c.getSharedPreferences("launcher", Context.MODE_PRIVATE).edit()
            .putString("pins", pins.joinToString("\n") { "${it.pkg}\t${it.id}\t${it.label}" }).apply()
    }

    fun add(c: Context, pin: Pin) {
        load(c)
        if (pins.none { it.pkg == pin.pkg && it.id == pin.id }) { pins.add(pin); save(c) }
    }

    fun remove(c: Context, pin: Pin) { pins.remove(pin); save(c) }
}

/**
 * Приймає закріплення ярлика від системи («Додати на головний екран» у Chrome тощо).
 * Працює, коли CatPix обрано головним екраном. Ярлик з'являється рядком на головному.
 */
class PinShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching {
            val request = getSystemService(LauncherApps::class.java).getPinItemRequest(intent)
            if (request != null && request.requestType == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT && request.isValid) {
                val info = request.shortcutInfo
                if (info != null && request.accept()) {
                    val label = (info.shortLabel ?: info.id).toString().replace('\t', ' ').replace('\n', ' ').take(60)
                    PinStore.add(this, Pin(info.`package`, info.id, label))
                }
            }
        }
        finish()
    }
}
