package com.ecosystem.continuity.launcher

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.ecosystem.continuity.ui.ContinuityTheme

/**
 * Власний головний екран планшета. Це окремий вхід у застосунок: Lawnchair лишається за замовчуванням,
 * а цей лаунчер вмикається вручну (Налаштування → Програми → Програма за замовчуванням → Головний екран).
 * Повернутися назад можна тим самим шляхом.
 */
class LauncherActivity : ComponentActivity() {
    private var resumes by mutableIntStateOf(0)
    private var homePresses by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { ContinuityTheme { LauncherScreen(resumes, homePresses) } }
    }

    override fun onResume() {
        super.onResume()
        resumes++
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Кнопка «Додому», коли вже на головному екрані
        if (intent.action == Intent.ACTION_MAIN) homePresses++
    }
}
