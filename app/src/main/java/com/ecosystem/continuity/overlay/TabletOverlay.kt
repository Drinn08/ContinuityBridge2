package com.ecosystem.continuity.overlay

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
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

        /** Шубка котика: зберігається й одразу змінюється на острівці планшета. */
        fun coat(context: Context, name: String) {
            prefs(context).edit().putString("pet", name).apply()
            current?.setCoat(name)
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

    fun setCoat(name: String) { handler.post { island.cat.become(name) } }
    private val scope = MainScope()
    private val island = IslandView(app)
    private val card get() = island.content
    private var params: WindowManager.LayoutParams? = null
    private var mode = Mode.IDLE
    private var shownNote: SeenNote? = null
    private var added = false
    private var first = true
    private val startedAt = System.currentTimeMillis()
    private val backToIdle = Runnable { if (mode == Mode.NOTE) show(Mode.IDLE) }
    private val fallAsleep = Runnable { if (mode == Mode.IDLE) island.cat.mood = CatView.Mood.SLEEP }
    private val jobs = mutableListOf<Job>()
    private var targetW = 0
    private var targetH = 0

    private fun dp(value: Int) = (value * app.resources.displayMetrics.density).toInt()

    /** Екран вимкнено або йде годинник очікування: котик не рухається, острівець не малюється */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_SCREEN_ON) touched()
            // Підключили зарядку: котик іде лягати спати (сценка «спить»)
            if (i.action == Intent.ACTION_POWER_CONNECTED && awake() && !IslandGate.launcherFront) roamer?.trigger(CatRoamer.NAP)
            refreshCat()
        }
    }

    /** Котик зараз гуляє екраном, тож на острівці його немає */
    private var away = false
    private var roamer: CatRoamer? = null
    private fun roamOk() = awake() && mode == Mode.IDLE && !IslandGate.launcherFront

    private fun awake(): Boolean = app.getSystemService(PowerManager::class.java).isInteractive && !IslandGate.dreaming

    private fun refreshCat() {
        island.visibility = if (IslandGate.dreaming) View.GONE else View.VISIBLE
        if (IslandGate.launcherFront) island.cat.visibility = View.GONE
        else if (mode == Mode.IDLE && !away) island.cat.visibility = View.VISIBLE
        if (awake() && mode == Mode.IDLE && !IslandGate.launcherFront && !away) island.cat.resume() else island.cat.pause()
        if (roamOk()) roamer?.schedule() else roamer?.cancel(hard = !awake() || IslandGate.launcherFront)
    }

    /** Хтось доторкнувся до острівця чи щось прийшло: котик прокидається й знову засинає за дві хвилини тиші */
    private fun touched() {
        if (island.cat.mood == CatView.Mood.SLEEP) island.cat.mood = CatView.Mood.CALM
        handler.removeCallbacks(fallAsleep)
        handler.postDelayed(fallAsleep, 480_000)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun start() {
        island.cat.become(prefs(app).getString("pet", null) ?: "Рудик")
        val lp = WindowManager.LayoutParams(
            dp(70), dp(60),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(2)
        }
        params = lp
        island.onTap = { _, y -> tapped(y) }
        island.onSettled = { fitWindow() }
        try {
            wm.addView(island, lp)
            added = true
        } catch (e: RuntimeException) {
            return
        }
        app.registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_POWER_CONNECTED)
        })
        roamer = CatRoamer(app, wm, handler, island.cat, ::roamOk) { gone ->
            away = gone
            if (gone) touched()
            island.cat.alpha = if (gone) 0f else 1f
            if (!gone) refreshCat()
        }
        IslandGate.listener = { handler.post { refreshCat() } }
        jobs += scope.launch {
            NotificationBridge.callFlow.collect { call ->
                if (call != null) { show(Mode.CALL); roamer?.trigger(CatRoamer.ALERT) } else if (mode == Mode.CALL) show(Mode.IDLE)
                else render()
            }
        }
        jobs += scope.launch {
            NotificationBridge.lastNote.collect { note ->
                // Старе сповіщення, що було до запуску, не показуємо
                if (note != null && note.time >= startedAt && mode != Mode.CALL) {
                    shownNote = note
                    show(Mode.NOTE)
                    if (awake() && !IslandGate.launcherFront) roamer?.trigger(CatRoamer.NOTIFY)
                    island.cat.perk()
                    touched()
                    handler.removeCallbacks(backToIdle)
                    handler.postDelayed(backToIdle, 7000)
                }
            }
        }
        jobs += scope.launch { PcBridge.isReady.collect { updateDot(); if (mode == Mode.PANEL) render() } }
        jobs += scope.launch { PcBridge.pcName.collect { if (mode == Mode.PANEL) render() } }
        touched()
        show(Mode.IDLE)
    }

    fun stop() {
        handler.removeCallbacks(backToIdle)
        handler.removeCallbacks(fallAsleep)
        IslandGate.listener = null
        roamer?.cancel(); roamer = null
        jobs.forEach { it.cancel() }
        scope.cancel()
        island.cat.pause()
        runCatching { app.unregisterReceiver(screenReceiver) }
        if (added) runCatching { wm.removeView(island) }
        added = false
    }

    private fun tapped(y: Float) {
        touched()
        if (mode != Mode.IDLE) return
        if (y < island.catHeight - dp(2)) island.cat.pet() else show(Mode.PANEL)
    }

    private fun updateDot() {
        island.dotColor = if (PcBridge.isReady.value) Color.rgb(80, 220, 120) else Color.rgb(230, 80, 80)
    }

    private fun show(next: Mode) {
        mode = next
        render()
    }

    /** Будує вміст і запускає рух форми: контур тягнеться пружиною, вміст проявляється під ним */
    private fun render() {
        if (!added) return
        val screen = app.resources.displayMetrics.widthPixels
        updateDot()
        card.animate().cancel()
        if (mode == Mode.IDLE) {
            // Спокій: тонка напівпрозора пігулка, зверху котик
            val pillW = dp(60)
            val pillH = dp(12)
            val top = island.catHeight - dp(2)
            targetW = maxOf(pillW, island.catWidth) + dp(4)
            targetH = top + pillH + dp(8)
            island.contentW = targetW
            if (card.childCount > 0) card.animate().alpha(0f).setDuration(120).withEndAction {
                if (mode == Mode.IDLE) card.removeAllViews()
            }.start()
            island.cat.animate().cancel()
            if (!IslandGate.launcherFront) island.cat.visibility = View.VISIBLE
            if (!away) island.cat.animate().alpha(1f).setDuration(250).setStartDelay(150).start()
            grow(targetW, targetH)
            island.morph(pillW, pillH, top, 0.45f, first)
            first = false
            refreshCat()
            return
        }
        card.removeAllViews()
        card.setPadding(dp(16), dp(12), dp(16), dp(12))
        when (mode) {
            Mode.NOTE -> renderNote()
            Mode.CALL -> renderCall()
            Mode.PANEL -> renderPanel()
            else -> {}
        }
        val wide = minOf(dp(440), screen - dp(24))
        island.contentW = wide
        card.measure(
            View.MeasureSpec.makeMeasureSpec(wide, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        targetW = wide
        targetH = card.measuredHeight
        grow(targetW, targetH)
        card.alpha = 0f
        card.animate().alpha(1f).setDuration(200).setStartDelay(120).start()
        island.cat.animate().cancel()
        island.cat.animate().alpha(0f).setDuration(120).setStartDelay(0).withEndAction { refreshCat() }.start()
        island.morph(wide, targetH, 0, if (mode == Mode.PANEL) 0.97f else 0.95f, first)
        first = false
        island.requestLayout()
    }

    /** Вікно спершу стає не меншим за нову й стару форму, щоб рух не обрізало */
    private fun grow(w: Int, h: Int) {
        val lp = params ?: return
        lp.width = maxOf(w, island.shapeW)
        lp.height = maxOf(h, island.shapeH)
        runCatching { wm.updateViewLayout(island, lp) }
    }

    /** Рух скінчився: вікно стискається до справжнього розміру, щоб не закривати екран під собою */
    private fun fitWindow() {
        val lp = params ?: return
        if (lp.width == targetW && lp.height == targetH) return
        lp.width = targetW
        lp.height = targetH
        runCatching { wm.updateViewLayout(island, lp) }
        if (mode == Mode.IDLE && !IslandGate.launcherFront) island.cat.visibility = View.VISIBLE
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
        card.addView(label("Котик", 12f, Color.rgb(150, 150, 155), false))
        val cats = row().apply { setPadding(0, dp(4), 0, dp(4)) }
        for (coat in CatView.coats) cats.addView(button(coat.name, Color.rgb(60, 60, 70)) {
            island.cat.become(coat.name)
            prefs(app).edit().putString("pet", coat.name).apply()
            island.cat.pet()
        })
        card.addView(cats)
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
