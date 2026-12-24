package com.ecosystem.continuity.pc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer

class PcProtocolTest {
    /** Назви є частиною протоколу: такі самі у Phone/Wire.cs. */
    @Test
    fun newTypesMatchWindows() {
        assertEquals(listOf("PONG", "RELAY_KEY", "CRASH"), listOf(PcMessageType.PONG, PcMessageType.RELAY_KEY, PcMessageType.CRASH))
    }

    private fun bytes(value: Int) = ByteArray(32) { value.toByte() }

    private fun reader(data: ByteArray) = PcChannel(ByteArrayInputStream(data), ByteArrayOutputStream())

    /** Той самий приклад перевіряє SelfTest у програмі для Windows. */
    @Test
    fun codeMatchesWindows() {
        assertEquals("989 959", PcPairing.code(bytes(1), bytes(2), bytes(3)))
    }

    @Test
    fun framesSurviveRoundTrip() {
        val output = ByteArrayOutputStream()
        val channel = PcChannel(ByteArrayInputStream(ByteArray(0)), output)
        val message = PcMessage(PcMessageType.FILE_START, name = "фото 😀.jpg", fileId = 7, size = 5_000_000_000)
        channel.write(message)
        channel.writeChunk(7, byteArrayOf(1, 2, 3, 4), 3)

        val input = reader(output.toByteArray())
        assertEquals(message, input.readMessage())
        val chunk = input.read() as ChunkFrame
        assertEquals(7, chunk.fileId)
        assertArrayEquals(byteArrayOf(1, 2, 3), chunk.data)
    }

    /** Так виглядає повідомлення від JavaScriptSerializer у програмі для Windows. */
    @Test
    fun readsWindowsMessage() {
        val json = """{"type":"READY","deviceId":"","name":"PC","text":"","fileId":0,"size":0,"items":["100.64.0.1"]}"""
            .toByteArray()
        val frame = ByteBuffer.allocate(5 + json.size).putInt(1 + json.size).put(1.toByte()).put(json).array()
        assertEquals(
            PcMessage(PcMessageType.READY, name = "PC", items = listOf("100.64.0.1")),
            reader(frame).readMessage()
        )
    }

    @Test(expected = IOException::class)
    fun rejectsHugeFrame() {
        reader(ByteBuffer.allocate(4).putInt(Int.MAX_VALUE).array()).read()
    }

    @Test
    fun recognizesTailscaleAddresses() {
        assertEquals(true, Tailscale.isAddress("100.64.0.1"))
        assertEquals(true, Tailscale.isAddress("100.127.255.254"))
        assertEquals(false, Tailscale.isAddress("100.128.0.1"))
        assertEquals(false, Tailscale.isAddress("192.168.0.10"))
        assertEquals(false, Tailscale.isAddress("my-pc"))
    }

    @Test
    fun discoveryMessageSurvivesRoundTrip() {
        val message = PcMessage(PcMessageType.DISCOVER, text = "AbC+/=")
        val bytes = PcMessageCodec.encode(message)
        assertEquals(message, PcMessageCodec.decode(bytes, 0, bytes.size))
    }
}
