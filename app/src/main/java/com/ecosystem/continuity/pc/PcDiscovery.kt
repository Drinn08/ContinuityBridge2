package com.ecosystem.continuity.pc

import android.os.Build
import android.util.Log
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/** Комп'ютер, що відгукнувся в домашній мережі. */
data class FoundPc(val name: String, val address: String)

/**
 * Пошук комп'ютера в домашній мережі: телефон гукає всім, комп'ютер відповідає.
 * Відповіді не довіряємо: справжність комп'ютера перевіряє сертифікат під час з'єднання.
 */
object PcDiscovery {
    private const val TAG = "PcDiscovery"
    private const val PORT = 47821
    private const val REPEAT_MS = 500L

    /**
     * Блокує потік, тому викликати лише у фоні.
     * @param certificateHash збережений комп'ютер або "" для нових, що зараз чекають на телефон
     */
    fun find(certificateHash: String, timeoutMs: Long, google: Boolean = false): List<FoundPc> {
        val found = LinkedHashMap<String, FoundPc>()
        // Назву телефону кажемо лише тоді, коли додаємо новий комп'ютер: він покаже її в питанні
        val name = if (certificateHash.isEmpty()) Build.MODEL else ""
        val request = PcMessageCodec.encode(PcMessage(PcMessageType.DISCOVER, name = name, text = certificateHash, items = if (google) listOf("google") else emptyList()))
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                val end = System.nanoTime() + timeoutMs * 1_000_000
                var nextSend = System.nanoTime()
                while (System.nanoTime() < end) {
                    if (System.nanoTime() >= nextSend) {
                        broadcastAddresses().forEach { target ->
                            runCatching { socket.send(DatagramPacket(request, request.size, target, PORT)) }
                        }
                        nextSend = System.nanoTime() + REPEAT_MS * 1_000_000
                    }
                    val waitMs = (minOf(end, nextSend) - System.nanoTime()) / 1_000_000
                    socket.soTimeout = waitMs.coerceAtLeast(1).toInt()
                    val packet = DatagramPacket(ByteArray(4096), 4096)
                    try {
                        socket.receive(packet)
                    } catch (e: SocketTimeoutException) {
                        continue
                    }
                    val (hash, pc) = parse(packet, certificateHash) ?: continue
                    // Один комп'ютер може відповісти кілька разів
                    found.putIfAbsent(hash, pc)
                    if (certificateHash.isNotEmpty()) break
                }
            }
        } catch (e: IOException) {
            Log.i(TAG, "Discovery failed", e)
        }
        return found.values.toList()
    }

    private fun parse(packet: DatagramPacket, certificateHash: String): Pair<String, FoundPc>? {
        val message = runCatching { PcMessageCodec.decode(packet.data, 0, packet.length) }.getOrNull() ?: return null
        if (message.type != PcMessageType.FOUND || message.text.isEmpty()) return null
        if (certificateHash.isNotEmpty() && message.text != certificateHash) return null
        val address = packet.address.hostAddress ?: return null
        return message.text to FoundPc(message.name.ifBlank { address }.take(40), address)
    }

    private fun broadcastAddresses(): List<InetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.interfaceAddresses }
            .mapNotNull { it.broadcast }
            .distinct()
    }.getOrDefault(emptyList())
}
