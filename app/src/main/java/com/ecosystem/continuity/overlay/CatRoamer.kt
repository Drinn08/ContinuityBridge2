package com.ecosystem.continuity.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Котик, що сам виходить з острівця на екран, коли відкрита якась програма: шукає вільне місце
 * (кути й верхній край), сидить там і повертається. Це коротка сценка раз на хвилину-півтори,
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
    private var anim: ValueAnimator? = null
    private var running = false

    private val next = Runnable { start() }
    private val back = Runnable { walk(homeX(), homeY()) { finish() } }

    private fun screenW() = app.resources.displayMetrics.widthPixels
    private fun homeX() = (screenW() - home.measuredWidth) / 2
    private fun homeY() = dp(2)

    /** Планує наступну сценку через 40–90 секунд */
    fun schedule() {
        handler.removeCallbacks(next)
        if (!running) handler.postDelayed(next, 40_000L + (Math.random() * 50_000).toLong())
    }

    /** Умови зламались (екран згас, відкрився CatPix, прийшло сповіщення): котик одразу вдома */
    fun cancel() {
        handler.removeCallbacks(next)
        if (running) finish()
    }

    // Повноекранні ігри й відео без доступу до вмісту екрана не розпізнати (вікно накладки не бачить рядка стану),
    // тому котик виходить лише на 15–20 секунд раз на хвилину-півтори й не ловить дотики.
    private fun fullscreen() = false

    private fun start() {
        android.util.Log.d("CatRoam", "start running=$running can=${canRoam()} w=${home.measuredWidth}")
        if (running) return
        if (!canRoam() || fullscreen() || home.measuredWidth == 0) { schedule(); return }
        val cat = CatView(app).apply { become(home.coatName()) }
        val w = home.measuredWidth
        val h = home.measuredHeight
        val p = WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = homeX(); y = homeY() }
        try { wm.addView(cat, p) } catch (e: RuntimeException) { schedule(); return }
        view = cat; lp = p; running = true
        onAway(true)
        cat.resume()
        // Вільні місця без доступу до вмісту екрана: два верхні кути й верх на чверті ширини
        val sw = screenW()
        val spots = listOf(
            dp(12) to dp(4), sw - w - dp(12) to dp(4),
            sw / 4 - w / 2 to dp(2), sw * 3 / 4 - w / 2 to dp(2),
        ).filter { abs(it.first - homeX()) > w }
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
        android.util.Log.d("CatRoam", "walk $sx,$sy -> $tx,$ty enabled=${ValueAnimator.areAnimatorsEnabled()}")
        val steps = ((abs(tx - sx) / d) / 90).toInt().coerceIn(2, 8)
        anim?.cancel()
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1400
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener {
                val t = it.animatedValue as Float
                p.x = sx + ((tx - sx) * t).toInt()
                p.y = sy + ((ty - sy) * t).toInt() - (abs(sin(t * PI * steps)) * dp(5) * (1f - t)).toInt()
                runCatching { wm.updateViewLayout(v, p) }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                var cancelled = false
                override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(a: android.animation.Animator) { android.util.Log.d("CatRoam", "end cancelled=$cancelled"); if (!cancelled) done() }
            })
            start()
        }
    }

    private fun finish() {
        android.util.Log.d("CatRoam", "finish")
        handler.removeCallbacks(back)
        anim?.cancel(); anim = null
        view?.let { it.pause(); runCatching { wm.removeView(it) } }
        view = null; lp = null; running = false
        onAway(false)
        schedule()
    }
}
