package com.ecosystem.continuity.pc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PeerSenderTest {
    private val written = CopyOnWriteArrayList<String>()
    private fun CountDownLatch.waitDone() = assertTrue(await(5, TimeUnit.SECONDS))

    @Test fun sendsInOrderFromAnotherThread() {
        val done = CountDownLatch(20)
        val threads = CopyOnWriteArrayList<Thread>()
        val sender = PeerSender({ listOf("a") }, { _, text -> threads += Thread.currentThread(); written += text; done.countDown() }, {})
        repeat(20) { sender.send("$it") }
        done.waitDone()
        assertEquals(List(20) { "$it" }, written)
        assertEquals(1, threads.distinct().size)
        assertNotEquals(Thread.currentThread(), threads.first())
    }

    @Test fun failedChannelIsClosedAndOthersStillReceive() {
        val done = CountDownLatch(1)
        val closed = CopyOnWriteArrayList<String>()
        val sender = PeerSender(
            { listOf("bad", "good") },
            { channel, text -> if (channel == "bad") throw java.io.IOException(); written += "$channel $text"; done.countDown() },
            { closed += it }
        )
        sender.send("x")
        done.waitDone()
        assertEquals(listOf("bad"), closed)
        assertEquals(listOf("good x"), written)
    }

    @Test fun waitingMessageSkipsChannelClosedMeanwhile() {
        val gate = PeerGate<String> {}
        gate.admit(gate.begin { "old" }!!, "a")
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val looked = CountDownLatch(2)   // перелік каналів узято і для «1», і для «2»
        val done = CountDownLatch(1)
        val sender = PeerSender(
            { gate.channels().also { looked.countDown() } },
            { channel, text ->
                if (text == "1") { entered.countDown(); release.await() }
                written += "$channel $text"
                if (text == "3") done.countDown()
            },
            {}
        )
        sender.send("1"); entered.waitDone()
        sender.send("2")
        gate.update { true }   // ключ змінився, поки «2» чекало в черзі
        release.countDown(); looked.waitDone()
        gate.admit(gate.begin { "new" }!!, "b")
        sender.send("3"); done.waitDone()
        assertEquals(listOf("a 1", "b 3"), written)
    }

    @Test fun pingStopsWhenLinkIsStopped() {
        val done = CountDownLatch(3)
        val sender = PeerSender({ listOf("a") }, { _, text -> written += text; done.countDown() }, {})
        var left = 3
        sender.pingWhile(1) { left-- > 0 }   // повертається сам, коли канал уже не потрібен
        done.waitDone()
        assertEquals(List(3) { PeerSender.PING }, written)
    }
}
