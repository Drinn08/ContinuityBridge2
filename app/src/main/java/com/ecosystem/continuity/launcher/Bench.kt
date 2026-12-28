package com.ecosystem.continuity.launcher

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

/** Тимчасовий вимірювач плавності: сам програє відкриття й закриття меню в кількох варіантах і рахує повільні кадри. */
internal object Bench {
    var request by mutableStateOf(false)
    var running by mutableStateOf(false)
    var lines by mutableStateOf(emptyList<String>())
    // Що вимкнено під час вимірювання
    var variant by mutableStateOf(0)
    val names = listOf("як зараз", "без буфера меню", "без головного екрана", "без затемнення шпалер", "без головного й без буфера")
    val noBuffer get() = variant == 1 || variant == 4
    val hideHome get() = variant == 2 || variant == 4
    val noScrim get() = variant == 3

    /** Збирає тривалості кадрів, поки виконується [block]. */
    suspend fun measure(activity: Activity, block: suspend () -> Unit): List<Float> {
        val out = ArrayList<Float>()
        val l = Window_OnFrame { out += it }
        val h = Handler(Looper.getMainLooper())
        activity.window.addOnFrameMetricsAvailableListener(l.listener, h)
        try { block() } finally { activity.window.removeOnFrameMetricsAvailableListener(l.listener) }
        return out
    }

    private class Window_OnFrame(val sink: (Float) -> Unit) {
        val listener = android.view.Window.OnFrameMetricsAvailableListener { _, m, _ ->
            sink(m.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000f)
        }
    }

    fun summary(name: String, what: String, frames: List<Float>): String {
        if (frames.isEmpty()) return "$name · $what: немає кадрів"
        val s = frames.sorted()
        val slow = frames.count { it > 11.1f } * 100 / frames.size
        val p95 = s[(s.size * 95 / 100).coerceAtMost(s.size - 1)]
        return "$name · $what: повільних $slow%, p95 ${"%.0f".format(p95)} мс, найгірший ${"%.0f".format(s.last())} мс (${frames.size} кадрів)"
    }
}

internal suspend fun runBench(activity: Activity, setDrawer: (Boolean) -> Unit, openFolder: (() -> Unit)?, closeFolder: () -> Unit) {
    Bench.lines = emptyList(); Bench.running = true
    delay(1500)
    for (v in Bench.names.indices) {
        Bench.variant = v
        delay(600)
        val open = ArrayList<Float>(); val close = ArrayList<Float>(); val fo = ArrayList<Float>()
        repeat(4) {
            open += Bench.measure(activity) { setDrawer(true); delay(900) }
            delay(300)
            close += Bench.measure(activity) { setDrawer(false); delay(900) }
            delay(500)
            if (openFolder != null) {
                fo += Bench.measure(activity) { openFolder(); delay(900) }
                closeFolder(); delay(700)
            }
        }
        Bench.lines = Bench.lines + Bench.summary(Bench.names[v], "меню відкр.", open) + Bench.summary(Bench.names[v], "меню закр.", close) +
            (if (openFolder != null) listOf(Bench.summary(Bench.names[v], "папка відкр.", fo)) else emptyList())
    }
    Bench.variant = 0; Bench.running = false
}
