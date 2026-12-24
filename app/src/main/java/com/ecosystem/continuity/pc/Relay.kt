package com.ecosystem.continuity.pc

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Зв'язок поза домом через посередника Cloudflare (замість Tailscale).
 * Посередник лише передає байти: TLS між телефоном і комп'ютером лишається наскрізним,
 * сертифікат комп'ютера перевіряється так само, як удома.
 */
object Relay {
    /** Умовна адреса в змаганні шляхів. */
    const val ADDRESS = "relay"
    private const val URL = "wss://continuity-relay.continuityrelay.workers.dev/phone"
    private const val READY_TIMEOUT_S = 25L
    private const val TOKEN_TIMEOUT_MS = 5_000L

    /** OkHttp розриває з'єднання, коли в черзі понад 16 МБ: великий файл читається швидше, ніж іде в мережу. */
    private const val MAX_QUEUE = 1024 * 1024L
    private const val ACK_EVERY = 256 * 1024L

    /** Останній токен Google: посереднику він потрібен лише в момент підключення. */
    @Volatile var token: String? = null
    @Volatile var tokenAt = 0L

    fun remember(jwt: String) { token = jwt; tokenAt = System.currentTimeMillis() }

    /** Перепустка від комп'ютера. Посередник відхилив її - до нової користуємось токеном Google. */
    @Volatile private var key = ""
    @Volatile private var rejectedKey = ""

    /** Комп'ютер щойно підтвердив перепустку: навіть якщо колись її відхилили, вона знову діє. */
    fun keyConfirmed() { rejectedKey = "" }

    /**
     * Чи є з чим іти до посередника. Токен Google живе годину: якщо старий, пробуємо тихо взяти новий.
     * Без вікна Android може не відповісти взагалі, тому чекаємо недовго: інакше зупинився б увесь пошук комп'ютера.
     */
    fun fresh(context: android.content.Context, savedKey: String): Boolean {
        key = savedKey
        if (key.isNotEmpty() && key != rejectedKey) return true
        if (token != null && System.currentTimeMillis() - tokenAt < 40 * 60_000L) return true
        val jwt = kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withTimeoutOrNull(TOKEN_TIMEOUT_MS) { GoogleSignIn.silentToken(context) }
        }
        if (jwt != null) remember(jwt)
        return token != null && System.currentTimeMillis() - tokenAt < 55 * 60_000L
    }

    private val client = OkHttpClient.Builder().pingInterval(25, TimeUnit.SECONDS).build()

    /** Повертає звичайний сокет, байти якого йдуть через посередника до комп'ютера. */
    fun open(): Socket {
        val pass = key.takeIf { it.isNotEmpty() && it != rejectedKey }
        val authorization = if (pass != null) "Key $pass" else "Bearer ${token ?: throw IOException("No Google token")}"
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val client = Socket()
        val ready = CompletableFuture<Unit>()
        var inner: Socket? = null
        var ws: WebSocket? = null
        fun closeAll() {
            runCatching { ws?.close(1000, "bye") }
            runCatching { inner?.close() }
            runCatching { server.close() }
        }
        try {
            ws = this.client.newWebSocket(
                Request.Builder().url(URL).header("Authorization", authorization).build(),
                object : WebSocketListener() {
                    private var received = 0L
                    private var reported = 0L

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (text != "READY") return
                        // Повідомляємо комп'ютеру, що рахуємо отримане: тоді він не шле великий файл швидше, ніж ми встигаємо
                        webSocket.send("ack:0")
                        ready.complete(Unit)
                    }
                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        runCatching { inner?.getOutputStream()?.apply { write(bytes.toByteArray()); flush() } }
                            .onFailure { closeAll() }
                        received += bytes.size
                        if (received - reported >= ACK_EVERY) {
                            reported = received
                            webSocket.send("ack:$received")
                        }
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        ready.completeExceptionally(IOException("Relay closed: $reason"))
                        closeAll()
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        if (pass != null && response?.code == 401) rejectedKey = pass
                        ready.completeExceptionally(IOException(t))
                        closeAll()
                    }
                }
            )
            try {
                ready.get(READY_TIMEOUT_S, TimeUnit.SECONDS)
            } catch (e: Exception) {
                throw IOException("Relay not ready", e)
            }
            client.connect(java.net.InetSocketAddress("127.0.0.1", server.localPort), 3000)
            val accepted = server.accept()
            inner = accepted
            accepted.tcpNoDelay = true
            val socket = ws
            thread(isDaemon = true) {
                val buffer = ByteArray(16 * 1024)
                try {
                    val input = accepted.getInputStream()
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        while (socket.queueSize() > MAX_QUEUE && !accepted.isClosed) Thread.sleep(20)
                        if (!socket.send(buffer.toByteString(0, n))) break
                    }
                } catch (e: IOException) {
                    // сокет закрито
                }
                closeAll()
            }
            return client
        } catch (e: Exception) {
            closeAll()
            runCatching { client.close() }
            throw e
        }
    }
}
