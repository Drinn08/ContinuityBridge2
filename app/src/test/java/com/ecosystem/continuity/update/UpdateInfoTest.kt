package com.ecosystem.continuity.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class UpdateInfoTest {
    /** Саме такий файл створює .github/workflows/build.yml. */
    @Test
    fun readsFileFromBuild() {
        assertEquals(
            UpdateInfo(5, "1.4", "ab12"),
            UpdateInfo.parse("""{"versionCode":5,"versionName":"1.4","sha256":"ab12","new":1}""")
        )
    }

    @Test
    fun rejectsBrokenFiles() {
        listOf("", "{}", "<html>", """{"versionCode":5,"versionName":"../../evil","sha256":"a"}""").forEach {
            assertThrows(IOException::class.java) { UpdateInfo.parse(it) }
        }
    }
}
