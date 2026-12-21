package com.ecosystem.continuity.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.ecosystem.continuity.MainActivity
import com.ecosystem.continuity.pc.PcBridge
import com.ecosystem.continuity.pc.PcCallState
import com.ecosystem.continuity.services.NotificationBridge
import com.ecosystem.continuity.services.SeenNote
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Острівець зверху екрана (для планшета): сповіщення, дзвінки й керування комп'ютером.
 * Малюється поверх усіх програм, тому потрібен дозвіл «Поверх інших програм».
 */
class TabletOverlay private constructor(context: Context) {
    companion object {
        private var current: TabletOverlay? = null

        private fun prefs(context: Context) = context.getSharedPreferences("pc", Context.MODE_PRIVATE)

        /** За замовчуванням острівець вмикається лише на планшеті. */
        fun enabled(context: Context): Boolean = prefs(context).getBoolean(
            "overlay", context.resources.configuration.smallestScreenWidthDp >= 600
        )

        fun setEnabled(context: Context, on: Boolean) {
            val app = context.applicationContext
            prefs(app).edit().putBoolean("overlay", on).apply()
            if (on && !Settings.canDrawOverlays(app)) {
                app.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${app.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return
            }
            sync(app)
        }

        /** Вмикає або вимикає острівець відповідно до налаштування і дозволу. */
        fun sync(context: Context) {
            val app = context.applicationContext
            val want = enabled(app) && Settings.canDrawOverlays(app)
            if (want && current == null) {
                current = TabletOverlay(app).also { it.start() }
            } else if (!want) shutdown()
        }

        fun shutdown() {
            current?.stop()
            current = null
        }
    }

    private enum class Mode { IDLE, NOTE, CALL, PANEL }

    private val app = context.applicationContext
    private val wm = app.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val scope = MainScope()
    private val card = LinearLayout(app)
    private var mode = Mode.IDLE
    private var shownNote: SeenNote? = null
    private var added = false
    private val startedAt = System.currentTimeMillis()
    private val backToIdle = Runnable { if (mode == Mode.NOTE) show(Mode.IDLE) }
    private val jobs = mutableListOf<Job>()

    private fun dp(value: Int) = (value * app.resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    fun start() {
        card.orientation = LinearLayout.VERTICAL
        card.background = GradientDrawable().apply {
            setColor(Color.argb(245, 12, 12, 14))
            cornerRadius = dp(26).toFloat()
        }
        card.setPadding(dp(16), dp(10), dp(16), dp(10))
        val params = WindowManager.LayoutParams(
            dp(150), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(6)
        }
        try {
            wm.addView(card, params)
            added = true
        } catch (e: RuntimeException) {
            return
        }
        jobs += scope.launch {
            NotificationBridge.callFlow.collect { call ->
                if (call != null) show(Mode.CALL) else if (mode == Mode.CALL) show(Mode.IDLE)
                else render()
            }
        }
        jobs += scope.launch {
            NotificationBridge.lastNote.collect { note ->
                // Старе сповіщення, що було до запуску, не показуємо
                if (note != null && note.time >= startedAt && mode != Mode.CALL) {
                    shownNote = note
                    show(Mode.NOTE)
                    handler.removeCallbacks(backToIdle)
                    handler.postDelayed(backToIdle, 7000)
                }
            }
        }
        jobs += scope.launch { PcBridge.isReady.collect { render() } }
        jobs += scope.launch { PcBridge.pcName.collect { render() } }
        show(Mode.IDLE)
    }

    fun stop() {
        handler.removeCallbacks(backToIdle)
        jobs.forEach { it.cancel() }
        scope.cancel()
        if (added) runCatching { wm.removeView(card) }
        added = false
    }

    private fun show(next: Mode) {
        mode = next
        render()
    }

    private fun render() {
        if (!added) return
        card.removeAllViews()
        val screen = app.resources.displayMetrics.widthPixels
        val wide = minOf(dp(440), screen - dp(24))
        val params = card.layoutParams as WindowManager.LayoutParams
        params.width = if (mode == Mode.IDLE) WindowManager.LayoutParams.WRAP_CONTENT else wide
        // У спокої острівець малий і майже прозорий, як на ПК; у сповіщенні й панелі - щільніший
        (card.background as GradientDrawable).setColor(Color.argb(if (mode == Mode.IDLE) 110 else 240, 12, 12, 14))
        if (mode == Mode.IDLE) card.setPadding(dp(12), dp(5), dp(12), dp(5)) else card.setPadding(dp(16), dp(10), dp(16), dp(10))
        when (mode) {
            Mode.IDLE -> renderIdle()
            Mode.NOTE -> renderNote()
            Mode.CALL -> renderCall()
            Mode.PANEL -> renderPanel()
        }
        runCatching { wm.updateViewLayout(card, params) }
    }

    private fun renderIdle() {
        val ready = PcBridge.isReady.value
        val row = row()
        row.addView(label(if (ready) "●" else "●", 12f, if (ready) Color.rgb(80, 220, 120) else Color.rgb(230, 80, 80), false))
        row.addView(label("  " + (PcBridge.pcName.value ?: "ПК").take(10), 11f, Color.argb(200, 255, 255, 255), true))
        card.addView(row)
        card.setOnClickListener { show(Mode.PANEL) }
    }

    private fun renderNote() {
        val note = shownNote ?: return show(Mode.IDLE)
        card.addView(label(note.title, 14f, Color.WHITE, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        card.addView(label(note.text, 12f, Color.rgb(190, 190, 195), false).apply { maxLines = 8; ellipsize = android.text.TextUtils.TruncateAt.END })
        card.setOnClickListener {
            NotificationBridge.open(note.key)
            show(Mode.IDLE)
        }
    }

    private fun renderCall() {
        val call = NotificationBridge.call ?: return show(Mode.IDLE)
        val ringing = call.state == PcCallState.RINGING
        card.addView(label(if (ringing) "Вхідний дзвінок" else "Розмова", 12f, Color.rgb(190, 190, 195), false))
        card.addView(label(call.caller.ifEmpty { "Невідомий" }, 18f, Color.WHITE, true))
        val buttons = row().apply { setPadding(0, dp(8), 0, 0) }
        if (ringing) buttons.addView(button("Прийняти", Color.rgb(40, 160, 80)) { NotificationBridge.send(call.answer ?: call.open) })
        buttons.addView(button(if (ringing) "Відхилити" else "Завершити", Color.rgb(200, 60, 60)) { NotificationBridge.send(call.decline) })
        card.addView(buttons)
        card.setOnClickListener(null)
        card.isClickable = false
    }

    private fun renderPanel() {
        val ready = PcBridge.isReady.value
        val name = PcBridge.pcName.value ?: "Комп'ютер"
        card.addView(label(name + if (ready) " · підключено" else " · немає зв'язку", 14f, Color.WHITE, true))
        val actions = row().apply { setPadding(0, dp(8), 0, dp(4)) }
        actions.addView(button("Заблокувати ПК", Color.rgb(60, 60, 70)) { PcBridge.lockPc() })
        actions.addView(button("Файли", Color.rgb(60, 60, 70)) {
            PcBridge.openFiles.value = true
            openApp()
            show(Mode.IDLE)
        })
        actions.addView(button("Застосунок", Color.rgb(60, 60, 70)) { openApp(); show(Mode.IDLE) })
        card.addView(actions)
        card.addView(label("Масштаб екрана планшета на ПК", 12f, Color.rgb(150, 150, 155), false))
        val scales = row().apply { setPadding(0, dp(4), 0, dp(4)) }
        for (p in intArrayOf(100, 125, 150)) scales.addView(button("$p%", Color.rgb(60, 60, 70)) { PcBridge.setScale(p) })
        card.addView(scales)
        val recent = NotificationBridge.recent.value
        if (recent.isEmpty()) {
            card.addView(label("Нових сповіщень немає", 12f, Color.rgb(150, 150, 155), false))
        } else {
            recent.take(5).forEach { note ->
                val item = LinearLayout(app).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(6), 0, dp(6))
                    setOnClickListener { NotificationBridge.open(note.key); show(Mode.IDLE) }
                }
                item.addView(label(note.title, 13f, Color.WHITE, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                item.addView(label(note.text, 12f, Color.rgb(190, 190, 195), false).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                card.addView(item)
            }
        }
        card.addView(button("Сховати", Color.rgb(40, 40, 46)) { show(Mode.IDLE) }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(6)
        })
        card.setOnClickListener(null)
        card.isClickable = false
    }

    private fun openApp() {
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun row() = LinearLayout(app).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean) = TextView(app).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun button(text: String, color: Int, onClick: () -> Unit): View = TextView(app).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(Color.WHITE)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(10), dp(14), dp(10))
        background = GradientDrawable().apply { setColor(color); cornerRadius = dp(18).toFloat() }
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(dp(3), 0, dp(3), 0)
        }
        setOnClickListener { onClick() }
    }
}
