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
    private var packagesTick by mutableIntStateOf(0)
    private val packageReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) { packagesTick++ }
    }
    private var homePresses by mutableIntStateOf(0)
    private lateinit var hub: WidgetHub

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Зверху завжди затемнені шпалери: значки рядка стану світлі, щоб час і дата читалися
        enableEdgeToEdge(statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        hub = WidgetHub(this)
        // Острівець із котиком живе у процесі програми: на планшеті, де CatPix головний екран, його запускаємо звідси
        runCatching { com.ecosystem.continuity.overlay.TabletOverlay.sync(applicationContext) }
        LauncherJournal.watchFrames(this)
        setContent {
            LauncherSettings.load(this)
            val th = LauncherSettings.theme
            ContinuityTheme(glass = false, forceDark = th == "dark", forceLight = th == "light", dynamic = true) {
                // Без Surface текст був би чорним за замовчуванням: задаємо колір теми
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.material3.LocalContentColor provides androidx.compose.material3.MaterialTheme.colorScheme.onBackground
                ) { LauncherScreen(packagesTick, homePresses, hub) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Список програм читаємо знову лише коли щось встановили чи видалили, а не щоразу
        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        registerReceiver(packageReceiver, filter)
        hub.start()
        packagesTick++
        com.ecosystem.continuity.overlay.IslandGate.launcherFront = true
    }

    override fun onStop() {
        super.onStop()
        runCatching { unregisterReceiver(packageReceiver) }
        hub.stop()
        com.ecosystem.continuity.overlay.IslandGate.launcherFront = false
    }

    override fun onDestroy() {
        super.onDestroy()
        LauncherJournal.stop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Кнопка «Додому», коли вже на головному екрані
        if (intent.action == Intent.ACTION_MAIN) homePresses++
    }
}
