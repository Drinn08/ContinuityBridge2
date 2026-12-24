package com.ecosystem.continuity.pc

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import kotlin.concurrent.thread

/** Останній текст, що пройшов між телефоном і ПК: щоб не пересилати його назад колом. */
object ClipSync {
    @Volatile var last = ""
}

/**
 * Фонове читання буфера. Android 10+ відмовляє застосунку у фоні й пише про це в журнал системи.
 * Бачимо відмову, на мить відкриваємо невидиме вікно (воно має фокус і може прочитати буфер).
 * Потрібні дві одноразові дозволи через ADB: tools/enable-background-clipboard.ps1.
 */
class ClipWatcher(private val context: Context) {
    @Volatile private var process: Process? = null
    @Volatile private var running = false
    @Volatile private var reader: Thread? = null
    private var visibleStart = false
    private val listener = android.content.ClipboardManager.OnPrimaryClipChangedListener { }

    fun start() {
        if (running || !allowed(context)) return
        running = true
        visibleStart = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance ==
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        // Без підписки Android не пише про відмову нам у журнал: підписка нічого не робить, лише викликає запис
        context.getSystemService(android.content.ClipboardManager::class.java).addPrimaryClipChangedListener(listener)
        reader = thread(name = "clip-watcher", isDaemon = true) {
            var pause = MIN_PAUSE_MS
            while (running) {
                val since = System.currentTimeMillis()
                readLog()
                // Читання журналу обірвалося: починаємо знову, а якщо обривається одразу, то дедалі рідше
                pause = if (System.currentTimeMillis() - since > MAX_PAUSE_MS) MIN_PAUSE_MS else (pause * 2).coerceAtMost(MAX_PAUSE_MS)
                try { Thread.sleep(pause) } catch (e: InterruptedException) { pause = MIN_PAUSE_MS }
            }
        }
    }

    private fun readLog() {
        var lastLaunch = 0L
        try {
            val p = Runtime.getRuntime().exec(arrayOf("logcat", "-T", "1", "ClipboardService:E", "*:S"))
            process = p
            p.inputStream.bufferedReader().forEachLine { line ->
                val now = System.currentTimeMillis()
                if (line.contains("Denying clipboard access to ${context.packageName}") && now - lastLaunch > 700) {
                    lastLaunch = now
                    try {
                        context.startActivity(
                            Intent(context, ClipSendActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                                .putExtra(ClipSendActivity.EXTRA_AUTO, true)
                        )
                    } catch (e: Exception) {
                        Log.w("ClipWatcher", "Cannot open clipboard window", e)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("ClipWatcher", "Log reading stopped", e)
        }
    }

    /**
     * Застосунок відкрили. Android дає читати журнал лише тому, хто попросив, поки був на екрані,
     * тож після запуску у фоні (перезавантаження, оновлення) просимо ще раз.
     */
    fun appOpened() {
        if (!running) { start(); return }
        if (visibleStart) return
        visibleStart = true
        process?.destroy()
        reader?.interrupt()
    }

    fun stop() {
        context.getSystemService(android.content.ClipboardManager::class.java).removePrimaryClipChangedListener(listener)
        running = false
        process?.destroy()
        process = null
        reader?.interrupt()
        reader = null
    }

    companion object {
        private const val MIN_PAUSE_MS = 5_000L
        private const val MAX_PAUSE_MS = 5 * 60_000L

        fun allowed(context: Context) =
            context.checkSelfPermission("android.permission.READ_LOGS") == PackageManager.PERMISSION_GRANTED
    }
}
