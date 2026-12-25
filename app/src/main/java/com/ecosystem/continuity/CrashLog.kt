package com.ecosystem.continuity

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Записує збої застосунку. Файл crash.log читає ADB, а crash-pending.txt іде на ПК при наступному з'єднанні
 * (повідомлення CRASH), тож про збій стає відомо, навіть якщо телефон далеко від дому.
 */
object CrashLog {
    private const val TAG = "CrashLog"
    private const val MAX_STACK = 6_000
    private const val MAX_FILE = 100_000L
    private const val MAX_SEND = 24_000
    private const val PREFS = "crash-log"
    private const val KEY_LAST_EXIT = "last-exit"

    fun install(app: Application) {
        val system = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            write(app, System.currentTimeMillis(), thread.name, error.stackTraceToString())
            system?.uncaughtException(thread, error)
        }
        File(app.filesDir, "crash-pending.txt").delete()   // лишився від 1.24 і 1.25, тепер лежить поза резервною копією
        try {
            checkLastExits(app)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Не вдалося прочитати причини завершення", e)
        }
    }

    /** Зависання (ANR) і збої рідного коду наш обробник не бачить, але їх пам'ятає сам Android. */
    private fun checkLastExits(app: Application) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val since = prefs.getLong(KEY_LAST_EXIT, 0)
        val exits = app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 20)
            .filter { it.timestamp > since }
        if (exits.isEmpty()) return
        for (exit in exits.sortedBy { it.timestamp }) {
            val what = when (exit.reason) {
                ApplicationExitInfo.REASON_ANR -> "ANR"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
                else -> continue
            }
            write(app, exit.timestamp, "system", "$what: ${exit.description.orEmpty()}")
        }
        prefs.edit().putLong(KEY_LAST_EXIT, exits.maxOf { it.timestamp }).apply()
    }

    /** Помилка, яку ми пережили, але про яку варто знати. Однакову пишемо не частіше ніж раз на годину. */
    fun note(context: Context, where: String, error: Throwable) {
        Log.w(TAG, where, error)
        val signature = where + error.javaClass.name + error.stackTrace.firstOrNull()
        val now = System.currentTimeMillis()
        synchronized(noted) {
            if (now - (noted[signature] ?: 0) < 3_600_000L) return
            if (noted.size > 50) noted.clear()
            noted[signature] = now
        }
        write(context, now, where, error.stackTraceToString())
    }

    private val noted = HashMap<String, Long>()

    /** У тексті помилки бувають назви файлів, адреси й уривки даних: лишаємо тільки назви помилок і місця в коді. */
    internal fun clean(stack: String) = stack.lineSequence().mapIndexedNotNull { index, line ->
        (if (index == 0) NAME else CODE).find(line)?.value
    }.joinToString("\n")

    private val NAME = Regex("""^[A-Za-z0-9_.$]+""")
    private val CODE = Regex("""^(Caused by: |Suppressed: )[A-Za-z0-9_.$]+|^\s+at .*|^\s*\.\.\. \d+ more""")

    /** Ще не надіслані збої або null. */
    fun pending(context: Context): String? = try {
        pendingFile(context).takeIf { it.length() > 0 }?.readText()?.takeLast(MAX_SEND)
    } catch (e: IOException) {
        null
    }

    fun clear(context: Context) {
        pendingFile(context).delete()
    }

    private fun pendingFile(context: Context) = File(context.noBackupFilesDir, "crash-pending.txt")

    private fun write(context: Context, time: Long, where: String, what: String) {
        try {
            val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(time))
            val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
            val text = "=== $date [$where v$version]\n${clean(what).take(MAX_STACK)}\n"
            append(pendingFile(context), text)
            context.getExternalFilesDir(null)?.let { append(File(it, "crash.log"), text) }
        } catch (e: Exception) {
            // Журнал не має сам ламати застосунок
            Log.w(TAG, "Збій не записано", e)
        }
    }

    private fun append(file: File, text: String) {
        if (file.length() > MAX_FILE) file.delete()
        file.appendText(text)
    }
}

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        // Лаунчер лише для планшета (найкоротша сторона від 600 dp): на телефоні його немає серед головних екранів
        val tablet = resources.configuration.smallestScreenWidthDp >= 600
        packageManager.setComponentEnabledSetting(
            android.content.ComponentName(this, com.ecosystem.continuity.launcher.LauncherActivity::class.java),
            if (tablet) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            android.content.pm.PackageManager.DONT_KILL_APP
        )
    }
}
