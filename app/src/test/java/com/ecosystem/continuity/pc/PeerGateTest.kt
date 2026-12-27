package com.ecosystem.continuity.pc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerGateTest {
    private val key = "k".repeat(44)
    private val closed = mutableListOf<String>()
    private val gate = PeerGate<String> { closed += it }

    @Test fun newKeyClosesAllChannels() {
        assertTrue(gate.admit(gate.begin { "old" }!!, "a"))
        assertTrue(gate.admit(gate.begin { "old" }!!, "b"))
        gate.update { true }
        assertEquals(listOf("a", "b"), closed)
        assertTrue(gate.channels().isEmpty())
    }

    @Test fun sameKeyKeepsChannels() {
        val started = gate.begin { "old" }!!
        gate.admit(gate.begin { "old" }!!, "a")
        gate.update { false }
        assertTrue(closed.isEmpty())
        assertEquals(listOf("a"), gate.channels())
        assertTrue(gate.admit(started, "b"))
    }

    @Test fun handshakeWithOldKeyIsRefusedAfterChange() {
        val started = gate.begin { "old" }!!
        gate.update { true }
        assertFalse(gate.admit(started, "late"))
        assertEquals(listOf("late"), closed)
        assertTrue(gate.channels().isEmpty())
        assertTrue(gate.admit(gate.begin { "new" }!!, "fresh"))
    }

    @Test fun noKeyNoTicket() = assertNull(gate.begin<String> { null })

    @Test fun peerInfoWithoutAddressesIsAccepted() {
        val info = PeerInfo.parse("$key|")
        assertNotNull(info)
        assertEquals(key, info!!.secret)
        assertTrue(info.ips.isEmpty())
    }

    @Test fun peerInfoWithAddresses() {
        assertEquals(listOf("10.0.0.2", "10.0.0.3"), PeerInfo.parse("$key|10.0.0.2,10.0.0.3")!!.ips)
        // Нові поля в кінці старий застосунок пропускає
        assertEquals(listOf("10.0.0.2"), PeerInfo.parse("$key|10.0.0.2|more")!!.ips)
    }

    @Test fun badPeerInfoIsIgnored() {
        assertNull(PeerInfo.parse(""))
        assertNull(PeerInfo.parse(key))
        assertNull(PeerInfo.parse("short|10.0.0.2"))
    }
}
