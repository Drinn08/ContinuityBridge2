package com.ecosystem.continuity.pc

import android.content.Context
import android.os.Build
import android.util.Base64
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Прямий вузький канал планшет <-> телефон, поки ПК вимкнений. Телефон слухає, планшет підключається.
 * Ключ видає ПК обом пристроям через уже перевірений канал (PEER_INFO); без нього ніхто не пройде рукостискання.
 * Усе шифроване AES-GCM, приймається лише дуже короткий перелік повідомлень (зараз тільки заряд).
 */
object PeerLink {
    private const val PORT = 47822
    private const val MAX_FRAME = 2048
    @Volatile private var generation = 0
    private val servers = CopyOnWriteArrayList<Channel>()
    @Volatile private var lastBattery: String? = null
    @Volatile private var running = false
    @Volatile private var listener: ServerSocket? = null
    private val handshakes = java.util.concurrent.Semaphore(4)
    private lateinit var appContext: Context

    private fun prefs() = appContext.getSharedPreferences("peer", Context.MODE_PRIVATE)
    private fun isTablet() = appContext.resources.configuration.smallestScreenWidthDp >= 600

    fun start(context: Context) {
        appContext = context.applicationContext
        if (running) return
        running = true
        val gen = ++generation
        Thread({ if (isTablet()) clientLoop(gen) else serverLoop(gen) }, "peer-link").apply { isDaemon = true }.start()
    }

    fun stop() { running = false; generation++; runCatching { listener?.close() }; listener = null; servers.forEach { it.close() }; servers.clear() }

    /** ПК прислав ключ і адреси інших пристроїв. */
    fun configure(secret: String, ips: List<String>) {
        prefs().edit().putString("secret", secret).putString("ips", ips.joinToString(",")).apply()
    }

    /** Телефон повідомляє заряд усім підключеним планшетам. */
    fun sendBattery(percent: Int, charging: Boolean) {
        val text = "BAT|${Build.MODEL.replace('|', ' ')}|$percent|${if (charging) "C" else ""}"
        lastBattery = text
        servers.forEach { runCatching { it.send(text) } }
    }

    /** Телефон показує свої сповіщення на планшеті: лише назва й текст, коротко. */
    fun sendNotification(title: String, text: String) {
        val clean = { v: String -> v.replace('|', ' ').replace('\n', ' ').take(120) }
        val line = "NOT|${clean(title)}|${clean(text)}"
        servers.forEach { runCatching { it.send(line) } }
    }

    private fun secret(): ByteArray? =
        prefs().getString("secret", null)?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() }
            ?.takeIf { it.size >= 16 }

    // ---- Телефон: слухає ----
    private fun serverLoop(gen: Int) {
        while (running && gen == generation) {
            try {
                if (secret() == null) { Thread.sleep(30_000); continue }   // без ключа порт не відкриваємо
                ServerSocket(PORT).use { server ->
                    listener = server
                    server.soTimeout = 0
                    while (running && gen == generation) {
                        val socket = server.accept()
                        if (gen != generation || servers.size >= 3 || !handshakes.tryAcquire()) { runCatching { socket.close() }; continue }
                        Thread({ serve(socket) }, "peer-in").apply { isDaemon = true }.start()
                    }
                }
            } catch (e: Exception) { Thread.sleep(30_000) } catch (e: OutOfMemoryError) { Thread.sleep(30_000) }
        }
    }

    private fun serve(socket: Socket) {
        var channel: Channel? = null
        var held = true
        try {
            // Загальний строк рукостискання 8 с: повільний клієнт відрізається
            val guard = Thread { Thread.sleep(8000); if (channel == null) runCatching { socket.close() } }.apply { isDaemon = true; start() }
            socket.soTimeout = 8000
            val key = secret() ?: return
            channel = try { Channel.accept(socket, key) } finally { held = false; handshakes.release() } ?: return
            servers.add(channel)
            lastBattery?.let { channel.send(it) }
            // Далі чекаємо лише на пінги: від планшета нічого, крім життя, не приймаємо
            socket.soTimeout = 120_000
            while (true) channel.receive()
        } catch (_: Exception) {
        } finally {
            if (held) handshakes.release()
            channel?.let { servers.remove(it); it.close() } ?: runCatching { socket.close() }
        }
    }

    // ---- Планшет: підключається ----
    private fun clientLoop(gen: Int) {
        while (running && gen == generation) {
            val key = secret()
            val ips = prefs().getString("ips", "")!!.split(',').filter { it.isNotBlank() }
            var connected = false
            if (key != null) for (ip in ips) {
                try {
                    val socket = Socket()
                    socket.connect(InetSocketAddress(ip, PORT), 3000)
                    socket.soTimeout = 8000
                    val channel = Channel.connect(socket, key)
                    if (channel == null) { socket.close(); continue }
                    connected = true
                    socket.soTimeout = 100_000
                    try {
                        while (running && gen == generation) handle(channel.receive())
                    } finally { channel.close() }
                } catch (_: Exception) {}
            }
            Thread.sleep(if (connected) 3_000 else 20_000)
        }
    }

    private fun handle(text: String) {
        val p = text.split('|')
        // Дозволено лише заряд і сповіщення (текст для показу, без дій)
        if (p.size == 3 && p[0] == "NOT") {
            PcBridge.phoneNotes.value = (listOf(p[1].take(120) to p[2].take(120)) + PcBridge.phoneNotes.value).take(3)
            return
        }
        if (p.size == 4 && p[0] == "BAT") {
            val pct = p[2].toIntOrNull()?.takeIf { it in 0..100 } ?: return
            PcBridge.phone.value = Triple(p[1].take(40), pct, p[3] == "C")
        }
    }

    /** Зашифрований двобічний канал: рукостискання HMAC, далі AES-GCM із лічильником. */
    private class Channel(private val socket: Socket, key: ByteArray, private val sendDir: Int) {
        private val input = DataInputStream(socket.getInputStream())
        private val output = DataOutputStream(socket.getOutputStream())
        private val sessionKey = SecretKeySpec(key, "AES")
        private var sent = 0L
        private var received = 0L

        @Synchronized fun send(text: String) {
            val data = text.toByteArray()
            require(data.size < MAX_FRAME)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, sessionKey, GCMParameterSpec(128, iv(sendDir, sent++)))
            val body = cipher.doFinal(data)
            output.writeInt(body.size); output.write(body); output.flush()
        }

        fun receive(): String {
            val n = input.readInt()
            if (n !in 16..MAX_FRAME + 16) throw java.io.IOException("bad frame")
            val body = ByteArray(n).also(input::readFully)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, sessionKey, GCMParameterSpec(128, iv(1 - sendDir, received++)))
            return String(cipher.doFinal(body))
        }

        fun close() { runCatching { socket.close() } }

        private fun iv(dir: Int, counter: Long): ByteArray {
            val b = ByteArray(12); b[3] = dir.toByte()
            for (i in 0 until 8) b[4 + i] = (counter shr (56 - 8 * i)).toByte()
            return b
        }

        companion object {
            private fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
                val mac = Mac.getInstance("HmacSHA256"); mac.init(SecretKeySpec(key, "HmacSHA256"))
                for (p in parts) mac.update(p)
                return mac.doFinal()
            }

            fun connect(socket: Socket, secret: ByteArray): Channel? {
                val input = DataInputStream(socket.getInputStream()); val output = DataOutputStream(socket.getOutputStream())
                val nc = ByteArray(16).also { SecureRandom().nextBytes(it) }
                output.write(nc); output.flush()
                val ns = ByteArray(16).also(input::readFully)
                val proof = ByteArray(32).also(input::readFully)
                if (!MessageDigest.isEqual(proof, hmac(secret, "srv".toByteArray(), nc, ns))) return null
                output.write(hmac(secret, "cli".toByteArray(), ns, nc)); output.flush()
                return Channel(socket, hmac(secret, "key".toByteArray(), nc, ns), 0)
            }

            fun accept(socket: Socket, secret: ByteArray): Channel? {
                val input = DataInputStream(socket.getInputStream()); val output = DataOutputStream(socket.getOutputStream())
                val nc = ByteArray(16).also(input::readFully)
                val ns = ByteArray(16).also { SecureRandom().nextBytes(it) }
                output.write(ns); output.write(hmac(secret, "srv".toByteArray(), nc, ns)); output.flush()
                val proof = ByteArray(32).also(input::readFully)
                if (!MessageDigest.isEqual(proof, hmac(secret, "cli".toByteArray(), ns, nc))) return null
                return Channel(socket, hmac(secret, "key".toByteArray(), nc, ns), 1)
            }
        }
    }
}
