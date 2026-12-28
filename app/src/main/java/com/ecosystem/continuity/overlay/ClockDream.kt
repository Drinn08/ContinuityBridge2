package com.ecosystem.continuity.overlay

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import com.ecosystem.continuity.pc.PcBridge
import com.ecosystem.continuity.services.NotificationBridge
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Режим очікування планшета в дусі iPhone StandBy: зліва аналоговий годинник, справа великі цифри.
 * Android сам вмикає його, коли планшет простоює (3 хвилини), і вимикає від першого дотику.
 * Вночі (22:00-07:00) усе стає червоним і майже темним, як нічний режим StandBy.
 * Повільно зсувається, щоб екран не вигорав. Оновлюється раз на хвилину: батарею не їсть.
 */
class ClockDream : DreamService() {
    private val handler = Handler(Looper.getMainLooper())
    private val scope = MainScope()
    private lateinit var column: LinearLayout
    private lateinit var face: AnalogFace
    private lateinit var time: TextClock
    private lateinit var date: TextClock
    private lateinit var status: TextView
    private val startedAt = System.currentTimeMillis()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun night(): Boolean {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return h >= 22 || h < 7
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        IslandGate.dreaming = true
        isInteractive = false // будь-який дотик закриває годинник
        isFullscreen = true
        isScreenBright = false

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        column = LinearLayout(this).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val side = if (wide) dp(300) else dp(280)
        face = AnalogFace(this)
        column.addView(face, LinearLayout.LayoutParams(side, side))

        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (wide) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.CENTER_HORIZONTAL
        }
        val bold = Typeface.create(Typeface.SANS_SERIF, 500, false)
        time = TextClock(this).apply {
            format24Hour = "HH:mm"
            format12Hour = "HH:mm"
            typeface = bold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (wide) 150f else 120f)
            includeFontPadding = false
            gravity = if (wide) Gravity.START else Gravity.CENTER
        }
        date = TextClock(this).apply {
            val f = "EEEE, d MMMM"
            format24Hour = f
            format12Hour = f
            isAllCaps = true
            letterSpacing = 0.12f
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = if (wide) Gravity.START else Gravity.CENTER
        }
        status = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        val full = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        right.addView(time, full)
        right.addView(date, full)
        right.addView(status, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(26); gravity = if (wide) Gravity.START else Gravity.CENTER_HORIZONTAL })
        // Ширина праворуч задана наперед: інакше напис міряється за першим коротким текстом і обрізається
        column.addView(right, LinearLayout.LayoutParams(
            if (wide) dp(560) else LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { if (wide) marginStart = dp(64) else topMargin = dp(24) })

        root.addView(column, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))
        setContentView(root)

        scope.launch { PcBridge.isReady.collect { refresh() } }
        scope.launch { PcBridge.pcName.collect { refresh() } }
        scope.launch { NotificationBridge.recent.collect { refresh() } }
        tick()
    }

    private val tickRun = Runnable { tick() }

    /** Раз на хвилину (рівно на її початку): колір, яскравість, стрілки, заряд, легкий зсув. */
    private fun tick() {
        refresh()
        val range = dp(36)
        column.animate().translationX(Random.nextInt(-range, range).toFloat())
            .translationY(Random.nextInt(-range, range).toFloat()).setDuration(4000).start()
        // Без зарядки годинник не висить вічно: за 10 хвилин екран гасне сам
        if (!charging() && System.currentTimeMillis() - startedAt > 10 * 60_000) {
            finish()
            return
        }
        val toNext = 60_000 - System.currentTimeMillis() % 60_000 + 200
        handler.postDelayed(tickRun, toNext)
    }

    private fun battery(): Intent? = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))

    private fun charging(): Boolean {
        val s = battery()?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        return s == BatteryManager.BATTERY_STATUS_CHARGING || s == BatteryManager.BATTERY_STATUS_FULL
    }

    private fun refresh() {
        if (!::status.isInitialized) return
        val night = night()
        // Вдень: білий і зелений (як острівець). Вночі: червоне, щоб не світило в очі
        val main = if (night) Color.rgb(255, 72, 60) else Color.WHITE
        val soft = if (night) Color.argb(150, 255, 72, 60) else Color.argb(140, 255, 255, 255)
        val accent = if (night) Color.rgb(255, 72, 60) else Color.rgb(72, 207, 133)
        time.setTextColor(if (night) main else Color.argb(240, 255, 255, 255))
        date.setTextColor(soft)
        window?.attributes = window?.attributes?.apply { screenBrightness = if (night) 0.02f else 0.18f }

        val b = battery()
        val level = b?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100) } ?: -1
        val ready = PcBridge.isReady.value
        val name = (PcBridge.pcName.value ?: "ПК").take(16)
        val notes = NotificationBridge.recent.value.size
        val parts = mutableListOf("${if (ready) "\u25CF" else "\u25CB"}  $name")
        if (notes > 0) parts += "$notes \u2709"
        if (level >= 0) parts += (if (charging()) "\u26A1 " else "") + "$level%"
        status.text = parts.joinToString("    ")
        status.setTextColor(if (ready) accent else soft)
        status.background = GradientDrawable().apply {
            setColor(if (night) Color.argb(24, 255, 72, 60) else Color.argb(28, 255, 255, 255))
            setStroke(dp(1), if (night) Color.argb(50, 255, 72, 60) else Color.argb(36, 255, 255, 255))
            cornerRadius = dp(40).toFloat()
        }
        face.setColors(main, soft, accent)
        face.invalidate()
    }

    override fun onDetachedFromWindow() {
        IslandGate.dreaming = false
        handler.removeCallbacks(tickRun)
        scope.cancel()
        super.onDetachedFromWindow()
    }
}

/** Аналоговий годинник: скляне коло, риски, чотири цифри, стрілки години й хвилини. */
private class AnalogFace(context: Context) : View(context) {
    private var main = Color.WHITE
    private var soft = Color.argb(140, 255, 255, 255)
    private var accent = Color.rgb(72, 207, 133)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val num = Typeface.create(Typeface.SANS_SERIF, 500, false)

    fun setColors(main: Int, soft: Int, accent: Int) {
        this.main = main; this.soft = soft; this.accent = accent
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(cx, cy) - 4f
        val u = r / 100f
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(20, 255, 255, 255)
        c.drawCircle(cx, cy, r, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f * u
        paint.color = Color.argb(46, Color.red(soft), Color.green(soft), Color.blue(soft))
        c.drawCircle(cx, cy, r, paint)
        // Риски
        paint.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 60) {
            val a = Math.toRadians(i * 6.0 - 90)
            val big = i % 5 == 0
            val r1 = r - (if (big) 14 else 9) * u
            val r2 = r - 5 * u
            paint.strokeWidth = (if (big) 2.4f else 1.1f) * u
            paint.color = if (big) soft else Color.argb(70, Color.red(soft), Color.green(soft), Color.blue(soft))
            c.drawLine(cx + cos(a).toFloat() * r1, cy + sin(a).toFloat() * r1, cx + cos(a).toFloat() * r2, cy + sin(a).toFloat() * r2, paint)
        }
        // Цифри 12, 3, 6, 9
        paint.style = Paint.Style.FILL
        paint.typeface = num
        paint.textSize = 17 * u
        paint.textAlign = Paint.Align.CENTER
        paint.color = main
        for ((n, deg) in listOf(12 to 0, 3 to 90, 6 to 180, 9 to 270)) {
            val a = Math.toRadians(deg - 90.0)
            val rr = r - 32 * u
            c.drawText("$n", cx + cos(a).toFloat() * rr, cy + sin(a).toFloat() * rr + 6 * u, paint)
        }
        // Стрілки
        val now = Calendar.getInstance()
        val m = now.get(Calendar.MINUTE) + now.get(Calendar.SECOND) / 60f
        val h = (now.get(Calendar.HOUR) % 12) + m / 60f
        hand(c, cx, cy, h * 30f, 50 * u, 5.5f * u, main)
        hand(c, cx, cy, m * 6f, 76 * u, 3.6f * u, main)
        paint.style = Paint.Style.FILL
        paint.color = accent
        c.drawCircle(cx, cy, 5.5f * u, paint)
        paint.color = Color.BLACK
        c.drawCircle(cx, cy, 2f * u, paint)
    }

    private fun hand(c: Canvas, cx: Float, cy: Float, deg: Float, len: Float, w: Float, color: Int) {
        val a = Math.toRadians(deg - 90.0)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = w
        paint.color = color
        c.drawLine(cx - cos(a).toFloat() * 10, cy - sin(a).toFloat() * 10, cx + cos(a).toFloat() * len, cy + sin(a).toFloat() * len, paint)
    }
}
