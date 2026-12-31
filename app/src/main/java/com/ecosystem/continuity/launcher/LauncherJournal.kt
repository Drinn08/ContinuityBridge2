package com.ecosystem.continuity.launcher

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import com.ecosystem.continuity.CrashLog

/**
 * Легкий журнал стану лаунчера для агента на ПК. Пише лише ТИПИ подій (назва класу), без тексту сповіщень,
 * календаря чи буфера. Події йдуть тим самим шляхом, що й збої: файл на планшеті, потім повідомлення CRASH
 * на ПК, де їх читає агент здоров'я екосистеми. Однакова подія не частіше разу на годину.
 */
object LauncherJournal {
    class SlowFrames : Exception()
    class LayoutRepaired : Exception()
    class LaunchFailed : Exception()
    class DeskSwitchFailed : Exception()

    fun note(context: Context, event: Exception) = runCatching { CrashLog.note(context, "launcher", event) }

    private var thread: HandlerThread? = null

    /** Рахує кадри довші за 100 мс; якщо їх багато за пів хвилини, пише подію SlowFrames. */
    fun watchFrames(activity: Activity) {
        val t = HandlerThread("catpix-frames").also { it.start(); thread = it }
        var window = 0L; var slow = 0
        val listener = Window_OnFrame { metrics ->
            val ms = metrics.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000
            val now = System.currentTimeMillis()
            if (now - window > 30_000) { window = now; slow = 0 }
            if (ms > 100 && ++slow == 15) note(activity.applicationContext, SlowFrames())
        }
        activity.window.addOnFrameMetricsAvailableListener(listener, Handler(t.looper))
    }

    private fun Window_OnFrame(block: (FrameMetrics) -> Unit) =
        android.view.Window.OnFrameMetricsAvailableListener { _, metrics, _ -> block(metrics) }

    fun stop() { thread?.quitSafely(); thread = null }
}
