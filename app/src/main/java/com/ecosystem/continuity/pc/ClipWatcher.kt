package com.ecosystem.continuity.pc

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
    private val listener = android.content.ClipboardManager.OnPrimaryClipChangedListener { }

    fun start() {
        if (running || !allowed(context)) return
        running = true
        // Без підписки Android не пише про відмову нам у журнал: підписка нічого не робить, лише викликає запис
        context.getSystemService(android.content.ClipboardManager::class.java).addPrimaryClipChangedListener(listener)
        thread(name = "clip-watcher", isDaemon = true) {
            var lastLaunch = 0L
            try {
                val p = Runtime.getRuntime().exec(arrayOf("logcat", "-T", "1", "-v", "brief"))
                process = p
                var count = 0
                p.inputStream.bufferedReader().forEachLine { line ->
                    if (count++ % 500 == 0) Log.i("ClipWatcher", "lines=$count")
                    val now = System.currentTimeMillis()
                    if (line.contains("ClipboardService")) Log.i("ClipWatcher", line.take(120))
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
            running = false
        }
    }

    fun stop() {
        context.getSystemService(android.content.ClipboardManager::class.java).removePrimaryClipChangedListener(listener)
        running = false
        process?.destroy()
        process = null
    }

    companion object {
        fun allowed(context: Context) =
            context.checkSelfPermission("android.permission.READ_LOGS") == PackageManager.PERMISSION_GRANTED
    }
}
