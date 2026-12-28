package com.ecosystem.continuity.core

import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow

/** Запит на з'єднання з новим пристроєм: код має збігатися на обох екранах. */
data class PairingRequest(val deviceName: String, val code: String)

/**
 * Спільна точка доступу до мосту: екран читає звідси стан,
 * а екран і служби надсилають команди. Без запущеного мосту команди нічого не роблять.
 */
object Bridge {
    const val STATUS_OFF = "Відключено"

    val status = MutableStateFlow(STATUS_OFF)
    val isRunning = MutableStateFlow(false)
    val pairingRequest = MutableStateFlow<PairingRequest?>(null)
    val lastMessage = MutableStateFlow("Немає вхідних пакетів")
    val notifications = MutableStateFlow<List<EcosystemPacket>>(emptyList())

    private var connection: BridgeConnection? = null

    fun send(type: String, body: String, title: String = "") {
        connection?.send(EcosystemPacket(type, Build.MODEL, title, body))
    }

    fun startPairing() { connection?.startPairing() }
    fun confirmPairing() { connection?.confirmPairing() }
    fun rejectPairing() { connection?.rejectPairing() }
    fun forgetDevices() { connection?.forgetDevices() }

    internal fun attach(newConnection: BridgeConnection) {
        connection = newConnection
        isRunning.value = true
    }

    internal fun detach() {
        connection = null
        isRunning.value = false
        status.value = STATUS_OFF
    }
}
