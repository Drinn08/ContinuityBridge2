package com.ecosystem.continuity.core

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import java.security.MessageDigest

/**
 * З'єднання з іншим пристроєм через Nearby Connections: пошук, перевірка, обмін пакетами.
 *
 * Новий пристрій підтверджується кодом, після чого обидва зберігають спільний ключ.
 * Далі кожне з'єднання перевіряється цим ключем, перш ніж передавати дані.
 *
 * @param onNotice короткий стан для постійного сповіщення
 * @param onPacket пакет від перевіреного пристрою
 */
class BridgeConnection(
    context: Context,
    private val onNotice: (String) -> Unit,
    private val onPacket: (EcosystemPacket) -> Unit
) {
    private companion object {
        // V2: протокол з перевіркою пристроїв, несумісний зі старими збірками
        const val SERVICE_ID = "com.ecosystem.continuity.P2P_BRIDGE_V2"
        const val TAG = "ContinuityBridge"

        const val MIN_RETRY_MS = 2_000L
        const val MAX_RETRY_MS = 30_000L
        const val FALLBACK_REQUEST_MS = 10_000L
        const val HANDSHAKE_TIMEOUT_MS = 15_000L
        const val CONFIRM_TIMEOUT_MS = 60_000L
        const val PAIRING_MODE_MS = 120_000L
    }

    private class Peer(val id: String, val name: String)

    private class Session(
        val endpointId: String,
        val peer: Peer,
        /** null, якщо пристрій новий і його треба підтвердити кодом. */
        val trusted: TrustedDevice?,
        val connectionToken: ByteArray
    ) {
        val localRandom = PairingCrypto.random(32)
        var remoteRandom: ByteArray? = null
        var connected = false
        var ready = false
    }

    private val connectionsClient = Nearby.getConnectionsClient(context)
    private val trustStore = TrustStore(context)
    private val localDeviceName = "${Build.MANUFACTURER} ${Build.MODEL}"
    private val endpointName = "${trustStore.localId}|${localDeviceName.take(30)}"

    // Увесь стан нижче змінюється лише в головному потоці: там працюють і колбеки Nearby
    private val handler = Handler(Looper.getMainLooper())
    private var session: Session? = null
    private var requestedEndpointId: String? = null
    private val discovered = mutableMapOf<String, Peer>()
    private val rejectedPeers = mutableSetOf<String>()
    private var pairingMode = false
    private var problem: String? = null
    private var retryDelayMs = MIN_RETRY_MS

    private val fallbackToken = Any()
    private val restartRunnable = Runnable { if (session == null) startSearch() }
    private val pairingEndRunnable = Runnable { pairingMode = false }
    private val sessionTimeoutRunnable = Runnable {
        session?.let { current ->
            if (current.trusted == null) rejectedPeers += current.peer.id
            closeSession("час очікування вичерпано")
        }
    }

    // region Команди

    /** Починає пошук, якщо немає активного з'єднання. */
    fun start() {
        if (session == null) startSearch()
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        stopSearch()
        clearSession()
        connectionsClient.stopAllEndpoints()
    }

    fun send(packet: EcosystemPacket) {
        val current = session?.takeIf { it.ready } ?: return
        send(current, packet).addOnFailureListener { Log.w(TAG, "Send failed", it) }
    }

    fun confirmPairing() {
        val current = session ?: return
        if (Bridge.pairingRequest.value == null) return
        Bridge.pairingRequest.value = null
        Bridge.status.value = "Очікуємо підтвердження на ${current.peer.name}..."
        accept(current.endpointId)
    }

    fun rejectPairing() {
        val current = session ?: return
        if (Bridge.pairingRequest.value == null) return
        rejectedPeers += current.peer.id
        closeSession("ви відхилили ${current.peer.name}")
    }

    /** Дозволяє на дві хвилини з'єднатися з новим пристроєм. */
    fun startPairing() {
        dropSession()
        rejectedPeers.clear()
        pairingMode = true
        handler.removeCallbacks(pairingEndRunnable)
        handler.postDelayed(pairingEndRunnable, PAIRING_MODE_MS)
        restartNow()
    }

    fun forgetDevices() {
        dropSession()
        trustStore.clear()
        rejectedPeers.clear()
        restartNow()
    }

    // endregion

    // region Пошук

    private fun startSearch() {
        handler.removeCallbacks(restartRunnable)
        handler.removeCallbacksAndMessages(fallbackToken)
        stopSearch()
        discovered.clear()
        requestedEndpointId = null

        Bridge.status.value = "Пошук поруч ($localDeviceName)..." +
            (problem?.let { " Остання спроба: $it" } ?: "")
        onNotice("Пошук пристрою екосистеми...")

        val strategy = Strategy.P2P_POINT_TO_POINT
        connectionsClient.startAdvertising(
            endpointName, SERVICE_ID, connectionLifecycleCallback,
            AdvertisingOptions.Builder().setStrategy(strategy).build()
        ).addOnFailureListener(::onSearchFailed)

        connectionsClient.startDiscovery(
            SERVICE_ID, endpointDiscoveryCallback,
            DiscoveryOptions.Builder().setStrategy(strategy).build()
        ).addOnFailureListener(::onSearchFailed)
    }

    private fun stopSearch() {
        connectionsClient.stopAdvertising()
        connectionsClient.stopDiscovery()
    }

    private fun onSearchFailed(error: Exception) {
        val code = (error as? ApiException)?.statusCode
        if (code == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING ||
            code == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING
        ) return
        Log.w(TAG, "Search failed", error)
        if (session == null) {
            scheduleRestart("не вдалося почати пошук (${describe(error)}). Перевірте дозволи, Bluetooth і геолокацію")
        }
    }

    private fun describe(error: Exception): String =
        (error as? ApiException)?.let { ConnectionsStatusCodes.getStatusCodeString(it.statusCode) }
            ?: error.javaClass.simpleName

    /** Повторний пошук із затримкою, що зростає від 2 до 30 секунд. */
    private fun scheduleRestart(reason: String) {
        problem = reason
        Bridge.status.value = "Повторний пошук через ${retryDelayMs / 1000} с: $reason"
        handler.removeCallbacks(restartRunnable)
        handler.postDelayed(restartRunnable, retryDelayMs)
        retryDelayMs = (retryDelayMs * 2).coerceAtMost(MAX_RETRY_MS)
    }

    private fun restartNow() {
        problem = null
        retryDelayMs = MIN_RETRY_MS
        startSearch()
    }

    private fun parsePeer(endpointName: String): Peer? {
        val id = endpointName.substringBefore('|', "")
        if (id.isEmpty() || id == trustStore.localId) return null
        return Peer(id, endpointName.substringAfter('|'))
    }

    /** Нові пристрої допускаються лише до першого з'єднання або в режимі додавання. */
    private fun isAllowed(peer: Peer): Boolean = when {
        peer.id in rejectedPeers -> false
        pairingMode || trustStore.isEmpty -> true
        else -> trustStore.find(peer.id) != null
    }

    private val endpointDiscoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            val peer = parsePeer(info.endpointName) ?: return
            discovered[endpointId] = peer

            // Щоб пристрої не надсилали зустрічні запити, першим починає той, у кого менший id.
            // Другий підключається сам, лише якщо перший його так і не знайшов.
            if (trustStore.localId < peer.id) {
                requestConnection(endpointId)
            } else {
                handler.postDelayed({ requestConnection(endpointId) }, fallbackToken, FALLBACK_REQUEST_MS)
            }
        }

        override fun onEndpointLost(endpointId: String) {
            discovered.remove(endpointId)
        }
    }

    private fun requestConnection(endpointId: String) {
        val peer = discovered[endpointId] ?: return
        if (session != null || requestedEndpointId != null || !isAllowed(peer)) return

        requestedEndpointId = endpointId
        Bridge.status.value = "Знайдено: ${peer.name}. З'єднання..."
        connectionsClient.requestConnection(endpointName, endpointId, connectionLifecycleCallback)
            .addOnFailureListener { error ->
                Log.w(TAG, "Connection request failed", error)
                if (requestedEndpointId == endpointId && session == null) {
                    requestedEndpointId = null
                    scheduleRestart("запит не вдався (${describe(error)})")
                }
            }
    }

    // endregion

    // region З'єднання

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            val peer = parsePeer(info.endpointName)
            if (session != null || peer == null || !isAllowed(peer)) {
                connectionsClient.rejectConnection(endpointId)
                return
            }

            val trusted = if (pairingMode) null else trustStore.find(peer.id)
            session = Session(endpointId, peer, trusted, info.rawAuthenticationToken)
            handler.removeCallbacks(restartRunnable)

            if (trusted != null) {
                startSessionTimeout(HANDSHAKE_TIMEOUT_MS)
                Bridge.status.value = "Перевірка пристрою ${trusted.name}..."
                accept(endpointId)
            } else {
                startSessionTimeout(CONFIRM_TIMEOUT_MS)
                Bridge.status.value = "Підтвердіть з'єднання з ${peer.name}"
                onNotice("Новий пристрій: відкрийте застосунок і звірте код")
                Bridge.pairingRequest.value = PairingRequest(peer.name, info.authenticationDigits)
            }
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            val current = session
            if (current == null || current.endpointId != endpointId) {
                if (requestedEndpointId == endpointId && current == null) {
                    requestedEndpointId = null
                    scheduleRestart("з'єднання відхилено")
                }
                return
            }

            if (!result.status.isSuccess) {
                val rejected =
                    result.status.statusCode == ConnectionsStatusCodes.STATUS_CONNECTION_REJECTED
                if (rejected && current.trusted == null) rejectedPeers += current.peer.id
                clearSession()
                scheduleRestart(
                    if (rejected) "з'єднання відхилено. Щоб спробувати ще раз, натисніть «Додати пристрій» на обох"
                    else "помилка з'єднання"
                )
                return
            }

            current.connected = true
            stopSearch()
            startSessionTimeout(HANDSHAKE_TIMEOUT_MS)
            Bridge.status.value = "Перевірка пристрою ${current.peer.name}..."

            if (current.trusted != null) {
                val proof = PairingCrypto.proof(
                    PairingCrypto.decode(current.trusted.key), current.connectionToken, trustStore.localId
                )
                sendControl(current, PacketType.AUTH, proof)
            } else {
                sendControl(current, PacketType.PAIR, current.localRandom)
                finishPairing(current)
            }
        }

        override fun onDisconnected(endpointId: String) {
            if (session?.endpointId != endpointId) return
            clearSession()
            onNotice("Пошук пристрою...")
            scheduleRestart("зв'язок втрачено")
        }
    }

    private fun accept(endpointId: String) {
        connectionsClient.acceptConnection(endpointId, payloadCallback)
            .addOnFailureListener { error ->
                Log.w(TAG, "Accept failed", error)
                if (session?.endpointId == endpointId) closeSession("помилка з'єднання (${describe(error)})")
            }
    }

    private fun startSessionTimeout(delayMs: Long) {
        handler.removeCallbacks(sessionTimeoutRunnable)
        handler.postDelayed(sessionTimeoutRunnable, delayMs)
    }

    private fun clearSession() {
        handler.removeCallbacks(sessionTimeoutRunnable)
        Bridge.pairingRequest.value = null
        requestedEndpointId = null
        session = null
    }

    /** Розриває поточне з'єднання, не плануючи нового пошуку. */
    private fun dropSession() {
        val current = session ?: return
        clearSession()
        if (!current.connected) connectionsClient.rejectConnection(current.endpointId)
        connectionsClient.disconnectFromEndpoint(current.endpointId)
    }

    private fun closeSession(reason: String) {
        dropSession()
        scheduleRestart(reason)
    }

    // endregion

    // region Перевірка пристрою та пакети

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            val current = session?.takeIf { it.endpointId == endpointId } ?: return
            val bytes = payload.asBytes() ?: return
            runCatching {
                val packet = EcosystemPacket.fromBytes(bytes)
                // До завершення перевірки приймаються лише службові пакети
                if (current.ready) onPacket(packet) else handleHandshake(current, packet)
            }.onFailure { error ->
                Log.w(TAG, "Bad packet", error)
                if (!current.ready && session === current) closeSession("некоректна відповідь пристрою")
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {}
    }

    private fun handleHandshake(current: Session, packet: EcosystemPacket) {
        val trusted = current.trusted
        if (trusted == null && packet.type == PacketType.PAIR) {
            current.remoteRandom = PairingCrypto.decode(packet.body)
            finishPairing(current)
            return
        }
        if (trusted != null && packet.type == PacketType.AUTH) {
            val expected = PairingCrypto.proof(
                PairingCrypto.decode(trusted.key), current.connectionToken, trusted.id
            )
            if (MessageDigest.isEqual(expected, PairingCrypto.decode(packet.body))) {
                markReady(current)
            } else {
                closeSession("ключ ${trusted.name} не збігається. Натисніть «Додати пристрій» на обох")
            }
            return
        }
        // Один пристрій пам'ятає з'єднання, а інший ні
        if (trusted == null) rejectedPeers += current.peer.id
        closeSession("пристрої треба з'єднати заново. Натисніть «Додати пристрій» на обох")
    }

    private fun finishPairing(current: Session) {
        val remoteRandom = current.remoteRandom ?: return
        if (!current.connected) return
        val key = PairingCrypto.sharedKey(current.localRandom, remoteRandom)
        trustStore.add(TrustedDevice(current.peer.id, current.peer.name, PairingCrypto.encode(key)))
        pairingMode = false
        handler.removeCallbacks(pairingEndRunnable)
        markReady(current)
    }

    private fun markReady(current: Session) {
        current.ready = true
        handler.removeCallbacks(sessionTimeoutRunnable)
        problem = null
        retryDelayMs = MIN_RETRY_MS
        Bridge.status.value = "Підключено: ${current.peer.name}"
        onNotice("Зв'язок встановлено: ${current.peer.name}")
    }

    private fun sendControl(current: Session, type: String, data: ByteArray) {
        val packet = EcosystemPacket(
            type = type, senderDevice = Build.MODEL, body = PairingCrypto.encode(data)
        )
        send(current, packet).addOnFailureListener { error ->
            Log.w(TAG, "Handshake send failed", error)
            if (session === current) closeSession("помилка перевірки (${describe(error)})")
        }
    }

    private fun send(current: Session, packet: EcosystemPacket) =
        connectionsClient.sendPayload(current.endpointId, Payload.fromBytes(packet.toBytes()))

    // endregion
}
