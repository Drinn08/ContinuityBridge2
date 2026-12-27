package com.ecosystem.continuity.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.view.Gravity
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Котик, що сам виходить з острівця на екран, коли відкрита якась програма: шукає вільне місце
 * (кути й верхній край), сидить там і повертається. Це коротка сценка перша через 8–15 с після відкриття програми, далі кожні 20–40 с,
 * між сценками вікно прибране, нічого не малюється й не рухається. Котик не ловить дотики
 * (FLAG_NOT_TOUCHABLE), тож програма під ним працює як завжди. У повноекранному режимі (ігри, відео)
 * і поки на екрані CatPix (там живе котик на картці ПК) не виходить: кіт завжди лише один.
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

    private var view: CatView? = null
    private var lp: WindowManager.LayoutParams? = null
    private var step: Runnable? = null
    private var running = false

    private val next = Runnable { start() }
    private val back = Runnable { walk(homeX() - ((lp?.width ?: home.measuredWidth) - home.measuredWidth) / 2, homeY()) { finish() } }

    private fun screenW() = app.resources.displayMetrics.widthPixels
    private fun homeX() = (screenW() - home.measuredWidth) / 2
    private fun homeY() = dp(2)

    /** Планує наступну сценку через 40–90 секунд */
    private var first = true
    fun schedule() {
        handler.removeCallbacks(next)
        if (!running) handler.postDelayed(next, if (first) 8_000L + (Math.random() * 7_000).toLong() else 20_000L + (Math.random() * 20_000).toLong())
    }

    /** Умови зламались (екран згас, відкрився CatPix, прийшло сповіщення): котик одразу вдома */
    fun cancel() {
        first = true
        handler.removeCallbacks(next)
        if (running) finish()
    }

    /** Повноекранна гра чи відео: системні панелі сховані. Вікно накладки теж отримує цей стан, доступ до вмісту екрана не потрібен */
    private fun fullscreen(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val ins = home.rootView.rootWindowInsets ?: return false
        val bars = ins.isVisible(WindowInsets.Type.statusBars())
        return !bars
    }

    private fun start() {
        if (running) return
        if (!canRoam() || fullscreen() || home.measuredWidth == 0) { schedule(); return }
        val cat = CatView(app).apply { become(home.coatName()); rim = true; grow(1.7f); busyEvery = 2500L to 3000L }
        val w = (home.measuredWidth * 1.7f).toInt()
        val h = (home.measuredHeight * 1.7f).toInt()
        val p = WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = homeX() - (w - home.measuredWidth) / 2; y = homeY() }
        try { wm.addView(cat, p) } catch (e: RuntimeException) { schedule(); return }
        first = false
        view = cat; lp = p; running = true
        onAway(true)
        cat.resume()
        // Вільні місця без доступу до вмісту екрана: два верхні кути й верх на чверті ширини
        val sw = screenW()
        val spots = listOf(
            dp(12) to dp(4), sw - w - dp(12) to dp(4),
            sw / 4 - w / 2 to dp(2), sw * 3 / 4 - w / 2 to dp(2),
        ).filter { abs(it.first - (homeX() - (w - home.measuredWidth) / 2)) > w }
        val spot = spots.random()
        walk(spot.first, spot.second) {
            view?.perk()
            handler.postDelayed(back, 8_000L + (Math.random() * 7_000).toLong())
        }
    }

    /** Короткий перехід із підстрибуванням; кадри йдуть лише поки котик іде */
    private fun walk(tx: Int, ty: Int, done: () -> Unit) {
        val p = lp ?: return
        val v = view ?: return
        val sx = p.x; val sy = p.y
        v.stride(if (tx >= sx) 1 else -1)
        val steps = ((abs(tx - sx) / d) / 90).toInt().coerceIn(2, 8)
        step?.let { handler.removeCallbacks(it) }
        val t0 = android.os.SystemClock.uptimeMillis()
        val r = object : Runnable {
            override fun run() {
                val raw = ((android.os.SystemClock.uptimeMillis() - t0) / 1400f).coerceAtMost(1f)
                val t = 1f - Math.pow((1f - raw).toDouble(), 2.4).toFloat()
                p.x = sx + ((tx - sx) * t).toInt()
                p.y = sy + ((ty - sy) * t).toInt() - (abs(sin(t * PI * steps)) * dp(5) * (1f - t)).toInt()
                runCatching { wm.updateViewLayout(v, p) }
                if (raw < 1f) handler.postDelayed(this, 16) else { step = null; done() }
            }
        }
        step = r
        handler.post(r)
    }

    private fun finish() {
        handler.removeCallbacks(back)
        step?.let { handler.removeCallbacks(it) }; step = null
        view?.let { it.pause(); runCatching { wm.removeView(it) } }
        view = null; lp = null; running = false
        onAway(false)
        schedule()
    }
}
