package com.ecosystem.continuity

import org.junit.Assert.assertEquals
import org.junit.Test

class CrashLogTest {
    /** Журнал іде на комп'ютер, і його читає помічник: жодного вільного тексту з помилки там бути не має. */
    @Test
    fun keepsOnlyCode() {
        val stack = "java.io.FileNotFoundException: /storage/emulated/0/Мій паспорт.pdf\nдругий рядок тексту.pdf\n" +
            "\tat com.ecosystem.continuity.pc.PcFiles.open(PcFiles.kt:12)\nCaused by: java.io.IOException: таємниця\n\t... 3 more"
        assertEquals(
            "java.io.FileNotFoundException\n\tat com.ecosystem.continuity.pc.PcFiles.open(PcFiles.kt:12)\nCaused by: java.io.IOException\n\t... 3 more",
            CrashLog.clean(stack)
        )
        assertEquals("ANR", CrashLog.clean("ANR: щось"))
    }
}
