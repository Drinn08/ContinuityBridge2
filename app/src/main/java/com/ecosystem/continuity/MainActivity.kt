package com.ecosystem.continuity

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import com.ecosystem.continuity.ui.MainScreen
import com.ecosystem.continuity.update.AppUpdate
import com.ecosystem.continuity.update.UpdateWorker

class MainActivity : ComponentActivity() {
    companion object {
        /** Відкрито зі сповіщення про нову версію. */
        const val EXTRA_UPDATE = "update"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UpdateWorker.schedule(this)
        // Після повороту екрана намір той самий, а оновлення вже запущено
        if (savedInstanceState != null || !updateFrom(intent)) AppUpdate.checkNow(quiet = true)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    MainScreen()
                }
            }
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
