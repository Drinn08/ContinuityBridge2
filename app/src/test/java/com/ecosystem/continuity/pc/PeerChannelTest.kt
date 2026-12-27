package com.ecosystem.continuity.pc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Справжні сокети в межах цього комп'ютера: рукостискання, шифрування й пінги разом. */
class PeerChannelTest {
    private val key = ByteArray(32) { 7 }
    private val pool = Executors.newCachedThreadPool()
    private val sockets = mutableListOf<Socket>()

    @After fun closeAll() { sockets.forEach { it.close() }; pool.shutdownNow() }

    /** Пара «планшет, телефон»; null там, де рукостискання не пройшло. */
    private fun connect(tabletKey: ByteArray, phoneKey: ByteArray, silenceMs: Int): Pair<PeerLink.Channel?, PeerLink.Channel?> =
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val tablet = Socket(server.inetAddress, server.localPort)
            val phone = server.accept()
            sockets += listOf(tablet, phone)
            sockets.forEach { it.soTimeout = 5000 }
            val accepted = pool.submit(Callable { runCatching { PeerLink.Channel.accept(phone, phoneKey) }.getOrNull() })
            val connected = PeerLink.Channel.connect(tablet, tabletKey)
            if (connected == null) tablet.close()
            (connected to accepted.get(6, TimeUnit.SECONDS)).also { sockets.filterNot { it.isClosed }.forEach { it.soTimeout = silenceMs } }
        }

    @Test fun pingsKeepQuietChannelAliveBothWays() {
        val (tablet, phone) = connect(key, key, silenceMs = 1000)
        val both = listOf(tablet!!, phone!!)
        val sender = PeerSender({ both }, PeerLink.Channel::send, PeerLink.Channel::close)
        pool.submit { sender.pingWhile(100) { true } }
        // 15 пінгів по 100 мс довші за строк тиші в 1 с: без пінгів receive() упав би
        val readers = both.map { c -> pool.submit(Callable { List(15) { c.receive() } }) }
        for (r in readers) assertTrue(r.get(10, TimeUnit.SECONDS).all { it == PeerSender.PING })
    }

    @Test fun dataGoesOnlyFromPhoneToTablet() {
        val (tablet, phone) = connect(key, key, silenceMs = 5000)
        val sender = PeerSender({ listOf(tablet!!, phone!!) }, PeerLink.Channel::send, PeerLink.Channel::close)
        sender.send("NOT|a|b") { it.toTablet }
        sender.send(PeerSender.PING)
        assertEquals(listOf("NOT|a|b", PeerSender.PING), List(2) { tablet!!.receive() })
        // Телефон самого сповіщення не бачить: першим до нього приходить пінг
        assertEquals(PeerSender.PING, phone!!.receive())
    }

    @Test fun oldKeyDoesNotConnect() {
        val (tablet, phone) = connect(ByteArray(32) { 1 }, key, silenceMs = 1000)
        assertNull(tablet)
        assertNull(phone)
    }
}
