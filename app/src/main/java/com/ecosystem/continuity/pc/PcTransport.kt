package com.ecosystem.continuity.pc

import android.annotation.SuppressLint
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/** Зашифроване з'єднання з комп'ютером. */
class PcTransport private constructor(
    private val socket: SSLSocket,
    val certificateHash: ByteArray
) {
    val channel = PcChannel(socket.inputStream, socket.outputStream)

    var readTimeoutMs: Int
        get() = socket.soTimeout
        set(value) { socket.soTimeout = value }

    /** Закриття TLS надсилає дані, а в головному потоці Android це заборонено. */
    fun close() {
        thread { runCatching { socket.close() } }
    }

    /**
     * Комп'ютер сам створює свій сертифікат, тому звичайна перевірка центрами сертифікації
     * тут не підходить. Замість неї сертифікат має точно збігатися зі збереженим,
     * а під час додавання його підтверджує користувач, порівнюючи код.
     */
    @SuppressLint("CustomX509TrustManager")
    private class PinnedCertificate(private val expected: ByteArray?) : X509TrustManager {
        lateinit var actual: ByteArray

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            actual = PcPairing.hash(chain[0].encoded)
            if (expected != null && !MessageDigest.isEqual(expected, actual)) {
                throw CertificateException("Unexpected certificate")
            }
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
            throw CertificateException("Not a server")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        private const val PORT = 47821
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val HANDSHAKE_TIMEOUT_MS = 15_000

        /** @param expectedHash збережений сертифікат або null, якщо комп'ютер лише додається */
        fun connect(address: String, expectedHash: ByteArray?): PcTransport {
            val viaRelay = address == Relay.ADDRESS
            val socket = if (viaRelay) Relay.open() else Socket()
            try {
                if (!viaRelay) socket.connect(InetSocketAddress(address, PORT), CONNECT_TIMEOUT_MS)
                socket.soTimeout = HANDSHAKE_TIMEOUT_MS
                socket.tcpNoDelay = true
                val trust = PinnedCertificate(expectedHash)
                val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
                val tls = context.socketFactory.createSocket(socket, address, PORT, true) as SSLSocket
                tls.startHandshake()
                return PcTransport(tls, trust.actual)
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
        }
    }
}
