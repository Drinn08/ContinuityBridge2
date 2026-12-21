package com.ecosystem.continuity

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.ecosystem.continuity.ui.ContinuityTheme
import com.ecosystem.continuity.ui.MainScreen
import com.ecosystem.continuity.update.AppUpdate
import com.ecosystem.continuity.update.UpdateWorker

class MainActivity : ComponentActivity() {
    companion object {
        /** Відкрито зі сповіщення про нову версію. */
        const val EXTRA_UPDATE = "update"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        UpdateWorker.schedule(this)
        com.ecosystem.continuity.pc.PcBridge.googleToken = { nonce ->
            com.ecosystem.continuity.pc.GoogleSignIn.token(this@MainActivity, nonce)
        }
        // Служба могла зупинитися сама: якщо користувач не вимикав зв'язок, піднімаємо її знову
        if (!com.ecosystem.continuity.pc.PcBridge.isRunning.value) {
            try { com.ecosystem.continuity.pc.PcBridge.resume(this) } catch (e: IllegalStateException) { /* фон не дозволив */ }
        }
        // Після повороту екрана намір той самий, а оновлення вже запущено
        if (savedInstanceState != null || !updateFrom(intent)) AppUpdate.checkNow(quiet = true)
        setContent {
            ContinuityTheme { MainScreen() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        updateFrom(intent)
    }

    private fun updateFrom(intent: Intent): Boolean {
        if (!intent.getBooleanExtra(EXTRA_UPDATE, false)) return false
        AppUpdate.install(this)
        return true
    }
}
