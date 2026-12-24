package com.ecosystem.continuity.pc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PhoneStorageTest {
    @Test
    fun rejectsPathsInNames() {
        listOf("..", ".", "", " ", "a/b", "a\\b", "a\u0000b").forEach { assertFalse(it, PhoneStorage.isPlainName(it)) }
        listOf("фото.jpg", "a b (1).txt", "..a").forEach { assertTrue(it, PhoneStorage.isPlainName(it)) }
    }

    @Test
    fun cleansOnlyOwnOldPartialFiles() {
        val folder = Files.createTempDirectory("storage").toFile()
        try {
            val old = System.currentTimeMillis() - 2 * 24 * 60 * 60 * 1000L
            val stale = File(folder, ".continuity123.part").apply { writeText("x"); setLastModified(old) }
            val recent = File(folder, ".continuity456.part").apply { writeText("x") }
            val users = File(folder, "movie.part").apply { writeText("x"); setLastModified(old) }
            PhoneStorage.cleanUp(folder)
            assertFalse(stale.exists())
            assertTrue(recent.exists() && users.exists())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun picksFreeName() {
        val folder = Files.createTempDirectory("storage").toFile()
        try {
            File(folder, "фото.jpg").writeText("1")
            assertEquals("фото (1).jpg", PhoneStorage.freeFile(folder, "фото.jpg").name)
            File(folder, "архів").mkdir()
            assertEquals("архів (1)", PhoneStorage.freeFile(folder, "архів").name)
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun fileListSurvivesRoundTrip() {
        val message = PcMessage(
            PcMessageType.FILES_RESULT, fileId = 3, size = 1,
            entries = listOf(PcFileEntry("DCIM", dir = true), PcFileEntry("відео.mp4", size = 5_000_000_000, time = 1))
        )
        val bytes = PcMessageCodec.encode(message)
        assertEquals(message, PcMessageCodec.decode(bytes, 0, bytes.size))
        if (bytes.isEmpty()) fail()
    }
}
