package com.ecosystem.continuity.pc

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow

/** Код, який має збігатися з кодом на екрані комп'ютера. */
data class PcPairingRequest(val code: String)

/** Спільна точка доступу до з'єднання з комп'ютером: екран читає стан і надсилає команди. */
object PcBridge {
    const val STATUS_OFF = "Відключено"

    val status = MutableStateFlow(STATUS_OFF)
    val isRunning = MutableStateFlow(false)
    val isReady = MutableStateFlow(false)
    val pcName = MutableStateFlow<String?>(null)
    val transfer = MutableStateFlow("")
    val pairingRequest = MutableStateFlow<PcPairingRequest?>(null)

    /** Удома комп'ютера немає, а Tailscale вимкнений і сам не ввімкнувся. */
    val needsTailscale = MutableStateFlow(false)

    private var connection: PcConnection? = null

    fun loadSaved(context: Context) {
        pcName.value = PcStore(context).load()?.name
    }

    fun connect(context: Context) {
        context.startForegroundService(Intent(context, PcBridgeService::class.java))
    }

    fun pair(context: Context, address: String) {
        context.startForegroundService(
            Intent(context, PcBridgeService::class.java)
                .putExtra(PcBridgeService.EXTRA_PAIR_ADDRESS, address.trim())
        )
    }

    fun disconnect(context: Context) {
        context.stopService(Intent(context, PcBridgeService::class.java))
    }

    fun forget(context: Context) {
        disconnect(context)
        PcStore(context).clear()
        pcName.value = null
    }

    fun answerPairing(accepted: Boolean) { connection?.answerPairing(accepted) }
    fun sendClipboard(text: String) { connection?.sendClipboard(text) }
    fun sendFiles(uris: List<Uri>) { connection?.sendFiles(uris) }
    fun lockPc() { connection?.lockPc() }
    fun sendNotification(title: String, text: String) { connection?.sendNotification(title, text) }

    internal fun attach(newConnection: PcConnection) {
        connection = newConnection
        isRunning.value = true
    }

    internal fun detach() {
        connection = null
        isRunning.value = false
        isReady.value = false
        pairingRequest.value = null
        needsTailscale.value = false
        status.value = STATUS_OFF
    }
}
