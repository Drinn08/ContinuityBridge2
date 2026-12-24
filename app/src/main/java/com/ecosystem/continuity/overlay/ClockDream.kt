package com.ecosystem.continuity.overlay

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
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
import java.util.Locale
import kotlin.random.Random

/**
 * Режим очікування планшета: великий годинник у стилі острівця.
 * Android сам вмикає його, коли планшет простоює (3 хвилини), і вимикає від першого дотику.
 * Затемнений, повільно зсувається, щоб екран не вигорав, показує зв'язок із ПК і заряд.
 */
class ClockDream : DreamService() {
    private val handler = Handler(Looper.getMainLooper())
    private val scope = MainScope()
    private lateinit var column: LinearLayout
    private lateinit var status: TextView
    private val startedAt = System.currentTimeMillis()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false // будь-який дотик закриває годинник
        isFullscreen = true
        isScreenBright = false // приглушена яскравість

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val thin = Typeface.create("sans-serif-thin", Typeface.NORMAL)
        val time = TextClock(this).apply {
            format24Hour = "HH:mm"
            format12Hour = "HH:mm"
            typeface = thin
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 170f)
            setTextColor(Color.argb(235, 255, 255, 255))
            includeFontPadding = false
            gravity = Gravity.CENTER
        }
        val date = TextClock(this).apply {
            val f = "EEEE, d MMMM"
            format24Hour = f
            format12Hour = f
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTextColor(Color.argb(150, 255, 255, 255))
            letterSpacing = 0.04f
            gravity = Gravity.CENTER
        }
        status = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.argb(200, 255, 255, 255))
            setPadding(dp(18), dp(9), dp(18), dp(9))
            background = GradientDrawable().apply {
                setColor(Color.argb(28, 255, 255, 255))
                setStroke(dp(1), Color.argb(36, 255, 255, 255))
                cornerRadius = dp(40).toFloat()
            }
        }
        val wide = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        column.addView(time, wide)
        column.addView(date, wide)
        column.addView(status, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(28) })
        root.addView(column, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))
        setContentView(root)

        scope.launch { PcBridge.isReady.collect { refresh() } }
        scope.launch { PcBridge.pcName.collect { refresh() } }
        scope.launch { NotificationBridge.recent.collect { refresh() } }
        refresh()
        tick()
    }

    /** Раз на хвилину: оновлює заряд і трохи зсуває годинник проти вигорання. */
    private val tickRun = Runnable { tick() }

    private fun tick() {
        refresh()
        val range = dp(40)
        column.animate().translationX(Random.nextInt(-range, range).toFloat())
            .translationY(Random.nextInt(-range, range).toFloat()).setDuration(4000).start()
        // Без зарядки годинник не висить вічно: за 10 хвилин екран гасне сам
        if (!charging() && System.currentTimeMillis() - startedAt > 10 * 60_000) {
            finish()
            return
        }
        handler.postDelayed(tickRun, 60_000)
    }

    private fun battery(): Intent? = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))

    private fun charging(): Boolean {
        val s = battery()?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        return s == BatteryManager.BATTERY_STATUS_CHARGING || s == BatteryManager.BATTERY_STATUS_FULL
    }

    private fun refresh() {
        if (!::status.isInitialized) return
        val b = battery()
        val level = b?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100) } ?: -1
        val dot = if (PcBridge.isReady.value) "\u25CF" else "\u25CB"
        val name = (PcBridge.pcName.value ?: "ПК").take(16)
        val notes = NotificationBridge.recent.value.size
        val parts = mutableListOf("$dot  $name")
        if (notes > 0) parts += "$notes ${if (Locale.getDefault().language == "uk") "сповіщ." else "new"}"
        if (level >= 0) parts += (if (charging()) "\u26A1 " else "") + "$level%"
        status.text = parts.joinToString("   ·   ")
        status.setTextColor(if (PcBridge.isReady.value) Color.argb(220, 72, 207, 133) else Color.argb(170, 255, 255, 255))
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(tickRun)
        scope.cancel()
        super.onDetachedFromWindow()
    }
}
