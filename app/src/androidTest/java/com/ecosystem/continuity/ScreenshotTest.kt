package com.ecosystem.continuity

import android.graphics.Bitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.ecosystem.continuity.pc.PcBridge
import com.ecosystem.continuity.pc.PcProblem
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Застосунок справді запускається, а екрани на вигаданих даних знімаються для перегляду. */
@RunWith(AndroidJUnit4::class)
class ScreenshotTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    private fun shot(name: String) {
        Thread.sleep(1500)
        val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "shots").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use {
            instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    /** Зміна теми перестворює екран, і він читає збережений комп'ютер наново, тому викликаємо щоразу. */
    private fun demoPc() {
        PcBridge.pcName.value = "DEMO-PC"
        PcBridge.isRunning.value = true
        PcBridge.isReady.value = true
        PcBridge.route.value = "домашня мережа"
        PcBridge.sharedFolder.value = "https://drive.google.com/drive/folders/demo"
    }

    private fun waitFor(text: String) {
        var found = device.wait(Until.findObject(By.text(text)), 60_000)
        // Повільний емулятор міг погасити екран або закрити його чужим вікном: будимо й чекаємо ще
        if (found == null) {
            device.wakeUp()
            device.executeShellCommand("wm dismiss-keyguard")
            found = device.wait(Until.findObject(By.text(text)), 60_000)
        }
        // Знімок показує, що було замість очікуваного
        if (found == null) shot("0-missing")
        assertNotNull("Немає на екрані: $text", found)
    }

    @Test
    fun screens() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor("Знайти комп'ютер")
            shot("1-first-start")

            demoPc()
            waitFor("Файли ПК")
            shot("2-home")

            // Немає зв'язку: головна пояснює чому і дає кнопку
            PcBridge.isReady.value = false
            PcBridge.problem.value = PcProblem.NOT_FOUND
            waitFor("Спробувати зараз")
            shot("5-no-connection")
            PcBridge.problem.value = null

            device.executeShellCommand("cmd uimode night yes")
            Thread.sleep(3000)
            demoPc()
            PcBridge.transfer.value = "Надсилання: відпустка.mp4 — 45%"
            waitFor("Надсилання: відпустка.mp4 — 45%")
            shot("3-home-dark")
            device.executeShellCommand("cmd uimode night no")
            Thread.sleep(3000)
            PcBridge.transfer.value = ""
            demoPc()

            device.wait(Until.findObject(By.desc("Налаштування")), 60_000).click()
            waitFor("Дозволи")
            shot("4-settings")
            device.pressBack()
            waitFor("Файли ПК")
        }
    }
}
