package com.ecosystem.continuity.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager

/**
 * Котик, що сам виходить з острівця на екран, коли відкрита якась програма. Це піксельна сценка на кілька десятків
 * секунд: він зістрибує, іде чи біжить вздовж верхнього краю, вмивається, гасає за клубком, куняє, тягнеться
 * до годинника чи ловить метелика, а потім іде назад і стрибає в острівець. Перша сценка через 8-15 с після відкриття програми,
 * далі раз на 45-90 с. Між сценками вікно прибране й нічого не малюється. Котик не ловить дотики
 * (FLAG_NOT_TOUCHABLE), тож програма під ним працює як завжди. У повноекранному режимі (ігри, відео)
 * і поки на екрані CatPix не виходить.
 */
class CatRoamer(
    context: Context,
    private val wm: WindowManager,
    private val handler: Handler,
    private val home: CatView,
    private val canRoam: () -> Boolean,
    private val onAway: (Boolean) -> Unit,
) {
    private val app = context.applicationContext
    private val d = app.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private var view: PixelCat? = null
    private var sentinel: View? = null
    private var running = false
    private var forced = false
    private var first = true

    companion object { const val NOTIFY = 5; const val ALERT = 6; const val NAP = 2; const val IDLE = 7 }

    private var pending = false
    private val next = Runnable { pending = false; start(-1) }

    /** Планує наступну сценку */
    fun schedule() {
        // Таймер, що вже йде, не скидаємо: острівець кличе це на кожну дрібну подію, і сценка ніколи б не почалась
        if (running || pending) return
        pending = true
        handler.postDelayed(next,
            if (first) 8_000L + (Math.random() * 7_000).toLong() else 45_000L + (Math.random() * 45_000).toLong())
    }

    /** Умови зламались (екран згас, відкрився CatPix, прийшло сповіщення): котик одразу вдома */
    fun cancel(hard: Boolean = true) {
        if (running && forced && !hard) return
        first = true
        pending = false
        handler.removeCallbacks(next)
        if (running) finish()
    }

    /** Подія змусила котика вийти: сповіщення (підбігає й штовхає лапою), дзвінок (насторожується), зарядка (лягає спати) */
    fun trigger(kind: Int) {
        if (running) return
        pending = false
        handler.removeCallbacks(next)
        start(kind)
    }

    /** Повноекранна гра чи відео: системні панелі сховані. Вікно накладки теж отримує цей стан, доступ до вмісту екрана не потрібен */
    private fun fullscreen(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val ins = home.rootView.rootWindowInsets ?: return false
        return !ins.isVisible(WindowInsets.Type.statusBars())
    }

    private fun start(kind: Int = -1) {
        if (running) return
        if (fullscreen() || home.measuredWidth == 0 || (kind < 0 && !canRoam())) { if (kind < 0) schedule(); return }
        val sw = app.resources.displayMetrics.widthPixels
        val cat = PixelCat(app, CatView.coats.firstOrNull { it.name == home.coatName() } ?: CatView.coats[0], sw, kind) { finish() }
        val p = WindowManager.LayoutParams(
            sw, cat.heightPx, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 0; y = 0 }
        try { wm.addView(cat, p) } catch (e: RuntimeException) { schedule(); return }
        // Крихітне вікно 1x1 лише слухає дотики поза собою: на будь-який дотик під час сценки котик тікає до острівця
        runCatching {
            val s = object : View(app) {
                override fun onTouchEvent(e: MotionEvent): Boolean { if (e.action == MotionEvent.ACTION_OUTSIDE) cat.flee(); return false }
            }
            val sp = WindowManager.LayoutParams(
                1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.BOTTOM or Gravity.END }
            wm.addView(s, sp); sentinel = s
        }
        first = false; forced = kind >= 0
        view = cat; running = true
        onAway(true)
        cat.start()
    }

    private fun finish() {
        forced = false
        view?.let { it.stop(); runCatching { wm.removeView(it) } }
        sentinel?.let { runCatching { wm.removeView(it) } }; sentinel = null
        view = null; running = false
        onAway(false)
        schedule()
    }
}
