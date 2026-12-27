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

    /** Удвічі частіше за найкоротший строк тиші (100 с на планшеті): один загублений пінг канал не рве. */
    private const val PING_MS = 45_000L
    @Volatile private var generation = 0
    /** Усі відкриті канали: на телефоні до планшетів, на планшеті до телефона. */
    private val gate = PeerGate<Channel> { it.close() }
    /** Дані йдуть лише від телефона планшетам, у зворотний бік самі пінги. */
    private val sender = PeerSender(gate::channels, Channel::send, Channel::close)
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
        Thread({ sender.pingWhile(PING_MS) { running && gen == generation } }, "peer-ping").apply { isDaemon = true }.start()
    }

    fun stop() { running = false; generation++; runCatching { listener?.close() }; listener = null; gate.update { true } }

    /**
     * ПК прислав ключ і адреси інших пристроїв. Новий ключ означає, що ПК когось забув:
     * усі канали зі старим закриваємо. Той самий ключ нічого не рве.
     * @param stillPaired перевіряється під замком: повідомлення, що спізнилося після «Забути», ключ не поверне
     */
    internal fun configure(info: PeerInfo, stillPaired: () -> Boolean) = gate.update {
        if (!stillPaired()) return@update false
        val changed = prefs().getString("secret", null) != info.secret
        // Порожній перелік із тим самим ключем не стирає відомих адрес
        if (changed || info.ips.isNotEmpty()) {
            val edit = prefs().edit().putString("secret", info.secret).putString("ips", info.ips.joinToString(","))
            // Новий ключ пишемо на диск одразу, щоб після збою не повернувся старий
            if (changed) edit.commit() else edit.apply()
        }
        changed
    }

    /** ПК забули або він забув нас: стираємо ключ, закриваємо канали й порт. Служба може бути й не запущена. */
    fun clear(context: Context) {
        gate.update {
            context.applicationContext.getSharedPreferences("peer", Context.MODE_PRIVATE).edit().clear().commit()
            true
        }
        runCatching { listener?.close() }
    }

    /** Телефон повідомляє заряд усім підключеним планшетам. */
    fun sendBattery(percent: Int, charging: Boolean) {
        val text = "BAT|${Build.MODEL.replace('|', ' ')}|$percent|${if (charging) "C" else ""}"
        lastBattery = text
        sender.send(text) { it.toTablet }
    }

    /** Телефон показує свої сповіщення на планшеті: лише назва й текст, коротко. */
    fun sendNotification(title: String, text: String) {
        val clean = { v: String -> v.replace('|', ' ').replace('\n', ' ').take(120) }
        sender.send("NOT|${clean(title)}|${clean(text)}") { it.toTablet }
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
                    // Ключ могли стерти, поки порт відкривався
                    while (running && gen == generation && secret() != null) {
                        val socket = server.accept()
                        if (gen != generation || gate.channels().size >= 3 || !handshakes.tryAcquire()) { runCatching { socket.close() }; continue }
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
            val ticket = gate.begin(::secret) ?: return
            channel = try { Channel.accept(socket, ticket.key) } finally { held = false; handshakes.release() } ?: return
            if (!gate.admit(ticket, channel)) return   // ключ змінився під час рукостискання
            lastBattery?.let { channel.send(it) }
            // Далі чекаємо лише на пінги: від планшета нічого, крім життя, не приймаємо
            socket.soTimeout = 120_000
            while (true) channel.receive()
        } catch (_: Exception) {
        } finally {
            if (held) handshakes.release()
            channel?.let { gate.remove(it); it.close() } ?: runCatching { socket.close() }
        }
    }

    // ---- Планшет: підключається ----
    private fun clientLoop(gen: Int) {
        while (running && gen == generation) {
            val ticket = gate.begin(::secret)
            val ips = prefs().getString("ips", "")!!.split(',').filter { it.isNotBlank() }
            var connected = false
            if (ticket != null) for (ip in ips) {
                try {
                    val socket = Socket()
                    socket.connect(InetSocketAddress(ip, PORT), 3000)
                    socket.soTimeout = 8000
                    val channel = Channel.connect(socket, ticket.key)
                    if (channel == null) { socket.close(); continue }
                    if (!gate.admit(ticket, channel)) break   // ключ змінився: далі пробуємо вже з новим
                    connected = true
                    socket.soTimeout = 100_000
                    try {
                        while (running && gen == generation) handle(channel.receive())
                    } finally { gate.remove(channel); channel.close() }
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
    internal class Channel(private val socket: Socket, key: ByteArray, private val sendDir: Int) {
        private val input = DataInputStream(socket.getInputStream())
        private val output = DataOutputStream(socket.getOutputStream())
        private val sessionKey = SecretKeySpec(key, "AES")
        private var sent = 0L
        private var received = 0L
        val toTablet get() = sendDir == 1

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
