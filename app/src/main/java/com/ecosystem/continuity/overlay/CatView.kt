package com.ecosystem.continuity.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import androidx.core.graphics.PathParser
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Котик з острівця на ПК (Character.cs), перенесений на планшет: ті самі фігури, ті самі шубки й звички.
 * Моргає, махає хвостом, вмивається, позіхає, мружиться, коли його гладять, і спить, коли нікого немає.
 * Батарею бережемо: поки котик не рухається, він нічого не малює й прокидається лише на наступну дію.
 */
class CatView(context: Context) : View(context) {
    class Coat(val name: String, fur: String, stripe: String, light: String, iris: String) {
        val fur = Color.parseColor(fur)
        val stripe = Color.parseColor(stripe)
        val light = Color.parseColor(light)
        val iris = Color.parseColor(iris)
    }

    enum class Mood { CALM, SLEEP }

    companion object {
        val coats = listOf(
            Coat("Рудик", "#F3A24F", "#D67A2B", "#FFF4E6", "#8CC63F"),
            Coat("Димок", "#98A2B3", "#6F7A8D", "#EEF1F6", "#F5B83D"),
            Coat("Нічка", "#3B3A48", "#2A2935", "#55536A", "#F4D13D"),
            Coat("Сніжок", "#F4F1EC", "#DAD2C6", "#FFFFFF", "#5BB4E8"),
        )

        // Одиниці малюнка, як на ПК: котик 46x40, навколо трохи місця для стрибка й хвоста
        private const val PAD_X = 3f
        private const val PAD_Y = 7f
        const val UNITS_W = 52f
        const val UNITS_H = 47f
        private const val FACE_Y = 15f
        private const val INK = 0xFF2B2430.toInt()
        private const val PINK = 0xFFF08FA0.toInt()
    }

    /** Одне рухоме значення: стоїть на місці (rest) або грає коротку анімацію ключами. */
    private class Prop(var rest: Double) {
        private var keys: DoubleArray? = null
        private var t0 = 0L
        private var dur = 1L
        private var cubic = false
        val busy get() = keys != null

        fun play(now: Long, seconds: Double, vararg v: Double) {
            keys = v
            t0 = now
            dur = (seconds * 1000).toLong().coerceAtLeast(1)
            cubic = false
        }

        fun ease(now: Long, to: Double, seconds: Double) {
            val from = get(now)
            rest = to
            if (seconds <= 0) { keys = null; return }
            keys = doubleArrayOf(from, to)
            t0 = now
            dur = (seconds * 1000).toLong().coerceAtLeast(1)
            cubic = true
        }

        fun stop() { keys = null }

        fun get(now: Long): Double {
            val k = keys ?: return rest
            val e = now - t0
            if (e >= dur) { keys = null; return rest }
            val seg = k.size - 1
            val x = e.toDouble() / dur * seg
            val i = min(x.toInt(), seg - 1)
            val f = x - i
            val s = if (cubic) 1 - (1 - f).pow(3) else (1 - cos(PI * f)) / 2
            return k[i] + (k[i + 1] - k[i]) * s
        }
    }

    private class Mark(val sign: String, val color: Int, val t0: Long, val x: Float, val top: Float)

    private val handler = Handler(Looper.getMainLooper())
    private var unit = resources.displayMetrics.density * 0.85f

    /** Збільшення котика (на екрані поверх програм він більший, щоб його було видно) */
    fun grow(k: Float) { unit = resources.displayMetrics.density * 0.85f * k; requestLayout(); invalidate() }

    /** Пауза між діями: на картці ПК і на екрані поверх програм котик заклопотаніший, ніж на острівці */
    var busyEvery = 6000L to 9000L
    private var coat = coats[0]
    /** Скільки тиші (без дотиків до екрана) потрібно, щоб котик позіхнув і заснув нерухомим кадром; 0 - ніколи */
    var autoSleepMs = 0L
    private var lastTouch = SystemClock.uptimeMillis()
    private var dozing = false
    private var dozeAt = 0L
    private val asleep: Boolean get() = mood == Mood.SLEEP || dozing
    private var hooked: android.view.Window? = null

    /** Сповіщення чи дзвінок: котик прокидається */
    fun rouse() = touched()

    /** Будь-який дотик до вікна програми будить котика й збиває відлік тиші */
    private fun touched() {
        lastTouch = SystemClock.uptimeMillis()
        dozeAt = 0L
        if (dozing) { dozing = false; pose(lastTouch); wake() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (autoSleepMs <= 0L) return
        var c = context
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        val w = (c as? android.app.Activity)?.window ?: return
        val orig = w.callback ?: return
        hooked = w
        w.callback = object : android.view.Window.Callback by orig {
            override fun dispatchTouchEvent(e: android.view.MotionEvent?): Boolean { touched(); return orig.dispatchTouchEvent(e) }
        }
        hookedOrig = orig
    }
    private var hookedOrig: android.view.Window.Callback? = null

    var mood = Mood.CALM
        set(v) {
            if (v == field) return
            field = v
            pose(SystemClock.uptimeMillis())
            wake()
        }
    private var paused = true

    // Рухомі суглоби
    private val sqX = Prop(1.0); private val sqY = Prop(1.0)
    private val hopX = Prop(0.0); private val hopY = Prop(0.0)
    private val breath = Prop(1.0)
    private val tilt = Prop(0.0); private val turn = Prop(0.0)
    private val lookX = Prop(0.0); private val lookY = Prop(0.0)
    private val sink = Prop(0.0)
    private val pupX = Prop(0.0); private val pupY = Prop(0.0); private val pupil = Prop(1.0)
    private val earL = Prop(0.0); private val earR = Prop(0.0)
    private val wash = Prop(0.0); private val washOp = Prop(0.0); private val restOp = Prop(1.0)
    private val yawX = Prop(0.0); private val yawY = Prop(0.0)
    private val t2x = Prop(37.0); private val t2y = Prop(29.0)
    private val t3x = Prop(42.0); private val t3y = Prop(24.0)
    private val all = listOf(sqX, sqY, hopX, hopY, breath, tilt, turn, lookX, lookY, sink, pupX, pupY, pupil,
        earL, earR, wash, washOp, restOp, yawX, yawY, t2x, t2y, t3x, t3y)

    private var aimX = 0.0
    private var aimY = 0.0
    private var goalX = 0.0
    private var goalY = 0.0
    private var wide = 1.0
    private var nextBlink = 0L
    private var nextAct = 0L
    private var nextGlance = 0L
    private var nextHeart = 0L
    private var blinkUntil = 0L
    private var shutUntil = 0L
    private var pettedUntil = 0L
    private var alertUntil = 0L
    private val marks = mutableListOf<Mark>()

    // Фігури (в одиницях малюнка)
    private fun p(d: String): Path = PathParser.createPathFromPathData(d)
    private val body = p("M9,40 C6,30 11,19 20,19 C29,19 34,30 31,40 Z")
    private val bodyStripes = p("M28.5,27 L32,28.5 M29.5,31 L33,32")
    private val belly = p("M14,40 C12,31 16,25 20,25 C24,25 28,31 26,40 Z")
    private val earOutL = p("M7,13 C6,7 6.5,2 8,1.2 C10,1 14.5,4 17,7 Z")
    private val earInL = p("M9,10 C8.6,7 8.8,4.6 9.4,4.2 C10.6,4.4 12.6,6 13.8,7.4 Z")
    private val earOutR = p("M33,13 C34,7 33.5,2 32,1.2 C30,1 25.5,4 23,7 Z")
    private val earInR = p("M31,10 C31.4,7 31.2,4.6 30.6,4.2 C29.4,4.4 27.4,6 26.2,7.4 Z")
    private val head = p("M20,4.5 C29,4.5 35,9 35,16 C35,23 28,26.5 20,26.5 C12,26.5 5,23 5,16 C5,9 11,4.5 20,4.5 Z")
    private val headStripes = p("M20,5 L20,9.5 M16,5.6 L16.8,9 M24,5.6 L23.2,9 M5.6,17 L9,17.2 M34.4,17 L31,17.2 M6.6,20.5 L9.6,19.8 M33.4,20.5 L30.4,19.8")
    private val muzzle = p("M20,18 C24,17 27,19 26.5,22 C26,25 23,26 20,26 C17,26 14,25 13.5,22 C13,19 16,17 20,18 Z")
    private val nose = p("M18.4,18.6 L21.6,18.6 L20,20.4 Z")
    private val mouthLine = p("M16.8,21.2 Q18.4,23 20,20.8 Q21.6,23 23.2,21.2")
    private val whiskers = p("M11,20.5 L3,19 M11,22 L3.4,23 M29,20.5 L37,19 M29,22 L36.6,23")
    private val shutL = p("M10,15 Q13,17.6 16,15")
    private val shutR = p("M24,15 Q27,17.6 30,15")
    private val happyL = p("M10,16 Q13,12 16,16")
    private val happyR = p("M24,16 Q27,12 30,16")

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val tailPath = Path()
    private val box = RectF()

    init {
        become(coat.name)
    }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension((UNITS_W * unit).toInt(), (UNITS_H * unit).toInt())
    }

    fun coatName() = coat.name

    fun become(name: String) {
        val next = coats.firstOrNull { it.name == name } ?: coats[0]
        // Compose викликає це при кожній перекомпозиції: перемальовуємо лише коли шубка справді змінилась
        if (next === coat && drawnOnce) return
        coat = next
        drawnOnce = true
        invalidate()
    }
    private var drawnOnce = false

    private val moves get() = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f

    // ===== КЕРУВАННЯ ЗЗОВНІ =====
    fun resume() {
        if (!paused) return
        paused = false
        val now = SystemClock.uptimeMillis()
        lastTouch = now; dozeAt = 0L
        if (dozing) { dozing = false; pose(now) }
        if (nextBlink == 0L) { nextBlink = now + 2000; nextAct = now + 2500; nextGlance = now + 1500 }
        wake()
    }

    fun pause() {
        paused = true
        handler.removeCallbacks(ticker)
        android.view.Choreographer.getInstance().removeFrameCallback(frameCb)
    }

    /** Щось прийшло: вуха вгору й маленький стрибок */
    fun perk() {
        if (asleep || !moves) return
        val now = SystemClock.uptimeMillis()
        hopY.play(now, 0.5, 0.0, -6.0, 0.0, -1.5, 0.0)
        sqY.play(now, 0.5, 0.9, 1.06, 0.92, 1.0)
        earL.play(now, 0.6, 0.0, 8.0, 8.0, 0.0)
        earR.play(now, 0.6, 0.0, -8.0, -8.0, 0.0)
        alertUntil = now + 4000
        nextAct = now + 2000
        wake()
    }

    /** Іде чи біжить: нахил уздовж руху, вуха назад, тіло трохи витягується, хвіст махнув; вага йде з підскоками вікна */
    fun stride(dir: Int) {
        if (asleep || !moves) return
        val now = SystemClock.uptimeMillis()
        tilt.play(now, 1.4, 0.0, 6.0 * dir, 6.0 * dir, 0.0)
        turn.play(now, 1.4, 0.0, 10.0 * dir, 10.0 * dir, 0.0)
        earL.play(now, 1.4, 0.0, -9.0, -9.0, 0.0)
        earR.play(now, 1.4, 0.0, 9.0, 9.0, 0.0)
        sqX.play(now, 1.4, 1.0, 1.06, 1.06, 1.0)
        sqY.play(now, 1.4, 1.0, 0.95, 0.95, 1.0)
        swish(now, 1)
        wake()
    }

    /** Котика гладять: мружиться й пускає сердечка */
    fun pet() {
        val now = SystemClock.uptimeMillis()
        pettedUntil = now + 1800
        alertUntil = now + 3000
        touched()
        if (mood == Mood.SLEEP) mood = Mood.CALM
        wake()
    }

    // ===== ЖИТТЯ =====
    private val ticker = Runnable { tick() }

    private fun wake() {
        if (paused) return
        handler.removeCallbacks(ticker)
        android.view.Choreographer.getInstance().removeFrameCallback(frameCb)
        handler.post(ticker)
    }

    // Значення, що закінчили рух, але не малюються (як лапа при вимкненій прозорості), самі не скидаються: скидаємо тут,
    // інакше котик вічно «зайнятий» і малює 30 кадрів на секунду
    private fun busy(now: Long): Boolean { all.forEach { it.get(now) }; return busyNow(now) }
    private fun busyNow(now: Long) = all.any { it.busy } || marks.isNotEmpty() || now < blinkUntil || now < shutUntil ||
        now < pettedUntil || abs(goalX - aimX) > 0.03 || abs(goalY - aimY) > 0.03

    private var lastTick = 0L
    private val frameCb = android.view.Choreographer.FrameCallback { tick() }

    private fun tick() {
        if (paused) return
        val now = SystemClock.uptimeMillis()
        // Поки котик рухається, кадри йдуть у такт екрана, але не частіше ~30 к/с: інтервали рівні, а не 32-57 мс від таймера
        if (lastTick != 0L && now - lastTick < 28L) { android.view.Choreographer.getInstance().postFrameCallback(frameCb); return }
        lastTick = now
        live(now)
        invalidate()
        val moving = busy(now)
        if (dozing && !moving) return      // заснув: нерухомий кадр, нічого не малюємо до дотику
        if (moving) android.view.Choreographer.getInstance().postFrameCallback(frameCb)
        else handler.postDelayed(ticker, (minOf(nextBlink, nextAct, nextGlance) - now).coerceIn(33L, 4000L))
    }

    private fun live(now: Long) {
        if (autoSleepMs > 0L && !dozing && mood != Mood.SLEEP && now - lastTouch > autoSleepMs) {
            if (dozeAt == 0L) { dozeAt = now + 1800; if (moves) act(now, 5) }      // позіхає
            else if (now > dozeAt) { dozing = true; dozeAt = 0L; pose(now) }       // і лягає
        }
        if (asleep) {                                // спить: зрідка пливе "z"
            if (now < nextAct) return
            nextAct = now + 7000
            if (moves) {
                breath.play(now, 3.2, 1.0, 1.05, 1.0)
                float(now, "z", Color.argb(200, 200, 200, 210))
            }
            return
        }
        val petted = now < pettedUntil
        if (now > nextGlance) {                      // дивиться то туди, то сюди
            nextGlance = now + 4500 + Random.nextLong(7000)
            goalX = Random.nextDouble(-0.9, 0.9)
            goalY = Random.nextDouble(-0.4, 0.5)
        }
        if (abs(goalX - aimX) > 0.03 || abs(goalY - aimY) > 0.03) {
            aimX += (goalX - aimX) * 0.22
            aimY += (goalY - aimY) * 0.22
            pupX.rest = aimX * 1.7; pupY.rest = aimY * 1.3
            lookX.rest = aimX * 1.6; lookY.rest = aimY * 1.2
            turn.rest = aimX * 5
        }
        val goalWide = if (now < alertUntil) 1.75 else 1.0   // чимось зайнятий: зіниці великі
        if (goalWide != wide) { wide = goalWide; pupil.ease(now, wide, 0.25) }
        if (petted && now > nextHeart) {
            nextHeart = now + 1100
            if (moves) { float(now, "\u2665", PINK); swish(now, 1) }
        }
        if (now > nextBlink) { blinkUntil = now + 130; nextBlink = now + 2000 + Random.nextLong(4000) }
        if (petted || now < nextAct) return
        if (moves) {
            // Без повторів поспіль: нова дія завжди інша, ніж дві останні
            var pick = if (now < alertUntil) 0 else Random.nextInt(1, 12)
            while (pick != 0 && (pick == lastAct || pick == prevAct)) pick = Random.nextInt(1, 12)
            prevAct = lastAct; lastAct = pick
            act(now, pick)
        }
        nextAct = now + busyEvery.first + Random.nextLong(busyEvery.second)
    }

    private fun pose(now: Long) {
        listOf(t2x, t2y, t3x, t3y, tilt, sink).forEach { it.stop() }
        val asleep = this.asleep
        t2x.rest = 37.0; t2y.rest = 29.0; t3x.rest = 42.0; t3y.rest = 24.0
        tilt.rest = 0.0
        sink.ease(now, if (asleep) 9.0 else 0.0, if (asleep) 0.9 else 0.35)
        sqY.ease(now, if (asleep) 0.86 else 1.0, if (asleep) 0.9 else 0.35)
        sqX.ease(now, if (asleep) 1.05 else 1.0, if (asleep) 0.9 else 0.35)
        if (asleep) {
            tailTo(now, 0.9, 46.0, 37.0, 39.0, 33.0)   // підгортає хвіст
            lookX.rest = 0.0; lookY.rest = 0.0; turn.rest = 0.0; pupX.rest = 0.0; pupY.rest = 0.0
            aimX = 0.0; aimY = 0.0; goalX = 0.0; goalY = 0.0
        }
        nextAct = now + if (asleep) 1500 else 3000
    }

    // Дрібні звички
    private fun act(now: Long, what: Int) {
        when (what) {
            0 -> {                                   // полює: припадає до землі й крутить задом
                sqY.play(now, 1.1, 1.0, 0.88, 0.88, 0.88, 1.0)
                hopX.play(now, 1.1, 0.0, -1.2, 1.2, -1.2, 1.2, 0.0)
                swish(now, 2)
            }
            1 -> swish(now, 2)
            2 -> (if (Random.nextBoolean()) earL else earR).play(now, 0.45, 0.0, -16.0, 9.0, -9.0, 0.0)
            3 -> tilt.play(now, 1.9, 0.0, 11.0, 11.0, 11.0, 0.0)
            4 -> {                                   // вмивається
                shutUntil = now + 2200
                washOp.play(now, 2.4, 0.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 0.0)
                restOp.play(now, 2.4, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)
                wash.play(now, 2.4, 6.0, -3.0, 1.0, -4.0, 1.0, -4.0, 1.0, 6.0)
                tilt.play(now, 2.4, 0.0, -7.0, -3.0, -8.0, -3.0, -8.0, -3.0, 0.0)
            }
            5 -> {                                   // позіхає
                shutUntil = now + 1300
                yawX.play(now, 1.5, 0.0, 1.0, 1.15, 1.0, 0.0)
                yawY.play(now, 1.5, 0.0, 0.9, 1.2, 0.9, 0.0)
                tilt.play(now, 1.5, 0.0, -5.0, -6.0, -4.0, 0.0)
                earL.play(now, 1.5, 0.0, -14.0, -14.0, 0.0)
                earR.play(now, 1.5, 0.0, 14.0, 14.0, 0.0)
            }
            6 -> {                                   // потягується
                shutUntil = now + 900
                sqX.play(now, 1.3, 1.0, 1.1, 1.1, 0.96, 1.0)
                sqY.play(now, 1.3, 1.0, 0.86, 0.86, 1.07, 1.0)
                swish(now, 1)
            }
            7 -> {                                   // ганяється за власним хвостом
                turn.play(now, 2.2, 0.0, 14.0, -14.0, 14.0, -14.0, 0.0)
                hopX.play(now, 2.2, 0.0, 1.6, -1.6, 1.6, -1.6, 0.0)
                tilt.play(now, 2.2, 0.0, 9.0, -9.0, 9.0, -9.0, 0.0)
                swish(now, 4)
            }
            8 -> {                                   // помічає метелика, дивиться вгору й стрибає
                float(now, "\uD83E\uDD8B", Color.WHITE)
                alertUntil = now + 2600
                lookY.play(now, 2.4, 0.0, -1.6, -1.6, -1.6, 0.0, 0.0)
                pupY.play(now, 2.4, 0.0, -2.0, -2.0, -2.0, 0.0, 0.0)
                sqY.play(now, 2.4, 1.0, 1.0, 0.86, 0.86, 1.1, 1.0)
                hopY.play(now, 2.4, 0.0, 0.0, 0.0, 0.0, -7.0, 0.0)
            }
            9 -> {                                   // грається клубком
                float(now, "\uD83E\uDDF6", Color.WHITE)
                hopX.play(now, 1.8, 0.0, -1.8, 1.8, -1.8, 1.8, 0.0)
                tilt.play(now, 1.8, 0.0, -8.0, 8.0, -8.0, 8.0, 0.0)
                swish(now, 2)
            }
            10 -> {                                  // штовхає лапою щось збоку
                tilt.play(now, 1.5, 0.0, 10.0, 10.0, 0.0)
                hopX.play(now, 1.5, 0.0, 2.2, 2.2, 0.0, 0.0)
                earL.play(now, 1.5, 0.0, -10.0, -10.0, 0.0)
                sqX.play(now, 1.5, 1.0, 1.08, 1.08, 1.0, 1.0)
            }
            11 -> {                                  // куняє клубочком і прокидається
                shutUntil = now + 3200
                sink.play(now, 3.4, 0.0, 7.0, 7.0, 7.0, 0.0)
                sqY.play(now, 3.4, 1.0, 0.88, 0.88, 0.88, 1.0)
                tailTo(now, 0.8, 46.0, 37.0, 39.0, 33.0)
                float(now, "z", Color.argb(200, 200, 200, 210))
            }
        }
    }

    private fun swish(now: Long, times: Int) {
        val xs = ArrayList<Double>().apply { add(42.0) }
        val ys = ArrayList<Double>().apply { add(24.0) }
        repeat(times) { xs += 45.0; ys += 27.0; xs += 37.0; ys += 25.0 }
        xs += 42.0; ys += 24.0
        val secs = 0.45 * times + 0.35
        t3x.play(now, secs, *xs.toDoubleArray())
        t3y.play(now, secs, *ys.toDoubleArray())
    }

    private fun tailTo(now: Long, seconds: Double, mx: Double, my: Double, ex: Double, ey: Double) {
        t2x.ease(now, mx, seconds); t2y.ease(now, my, seconds)
        t3x.ease(now, ex, seconds); t3y.ease(now, ey, seconds)
    }

    private fun float(now: Long, sign: String, color: Int) {
        marks += Mark(sign, color, now, 31f + Random.nextInt(5), if (sign == "z") 2f else -4f)
    }

    // ===== МАЛЮНОК =====
    private fun eyes(now: Long) = when {
        now < pettedUntil -> 2
        asleep || now < blinkUntil || now < shutUntil -> 1
        else -> 0
    }

    /** Тонка світла обводка для котика, що гуляє по темних програмах */
    var rim = false
    private var lastAct = -1
    private var prevAct = -1

    private fun rimLine(c: Canvas, path: Path, width: Float) {
        line.color = Color.WHITE; line.strokeWidth = width; line.alpha = 220
        c.drawPath(path, line)
    }

    private fun shape(c: Canvas, path: Path, color: Int?, stroke: Int? = null, thick: Float = 0f, alpha: Float = 1f) {
        if (rim && alpha > 0.5f) { if (color != null) rimLine(c, path, 2.2f) else if (stroke != null) rimLine(c, path, thick + 2.2f) }
        if (color != null) { fill.color = color; fill.alpha = (Color.alpha(color) * alpha).toInt(); c.drawPath(path, fill) }
        if (stroke != null) {
            line.color = stroke; line.strokeWidth = thick
            line.alpha = (Color.alpha(stroke) * alpha).toInt(); c.drawPath(path, line)
        }
    }

    private fun oval(c: Canvas, x: Float, y: Float, w: Float, h: Float, color: Int, stroke: Int? = null, alpha: Float = 1f) {
        box.set(x, y, x + w, y + h)
        if (rim && alpha > 0.5f) { line.color = Color.WHITE; line.strokeWidth = 2.2f; line.alpha = 220; c.drawOval(box, line) }
        fill.color = color; fill.alpha = (Color.alpha(color) * alpha).toInt()
        c.drawOval(box, fill)
        if (stroke != null) {
            line.color = stroke; line.strokeWidth = 0.7f; line.alpha = (Color.alpha(stroke) * alpha).toInt()
            c.drawOval(box, line)
        }
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        c.save()
        c.scale(unit, unit)
        c.translate(PAD_X, PAD_Y)
        // Усе тіло: присідання навколо лапок і стрибок
        c.translate(hopX.get(now).toFloat(), hopY.get(now).toFloat())
        c.scale(sqX.get(now).toFloat(), sqY.get(now).toFloat(), 20f, 40f)

        // Хвіст
        tailPath.reset()
        tailPath.moveTo(29f, 37f)
        tailPath.cubicTo(42f, 39f, t2x.get(now).toFloat(), t2y.get(now).toFloat(), t3x.get(now).toFloat(), t3y.get(now).toFloat())
        shape(c, tailPath, null, coat.fur, 5f)

        // Тулуб дихає
        c.save()
        c.scale(1f, breath.get(now).toFloat(), 20f, 40f)
        shape(c, body, coat.fur)
        shape(c, bodyStripes, null, coat.stripe, 1.6f)
        shape(c, belly, coat.light)
        c.restore()
        oval(c, 12f, 35f, 8f, 5f, coat.light, coat.stripe, restOp.get(now).toFloat())
        oval(c, 20f, 35f, 8f, 5f, coat.light, coat.stripe)

        // Голова: нахил, поворот, погляд, присідання
        c.save()
        c.translate(0f, sink.get(now).toFloat())
        c.translate(lookX.get(now).toFloat(), lookY.get(now).toFloat())
        c.rotate(turn.get(now).toFloat(), 20f, 24f)
        c.rotate(tilt.get(now).toFloat(), 20f, 24f)
        c.save(); c.rotate(earL.get(now).toFloat(), 11f, 9f)
        shape(c, earOutL, coat.fur); shape(c, earInL, PINK); c.restore()
        c.save(); c.rotate(earR.get(now).toFloat(), 29f, 9f)
        shape(c, earOutR, coat.fur); shape(c, earInR, PINK); c.restore()
        shape(c, head, coat.fur)
        shape(c, headStripes, null, coat.stripe, 1.5f)
        shape(c, muzzle, coat.light)

        val lid = if (coat.name == "Нічка") 0xFFA9A6C4.toInt() else INK
        when (eyes(now)) {
            0 -> {
                val px = pupX.get(now).toFloat(); val py = pupY.get(now).toFloat(); val ps = pupil.get(now).toFloat()
                for (x in floatArrayOf(13f, 27f)) {
                    oval(c, x - 3.4f, FACE_Y - 3.6f, 6.8f, 7.2f, coat.iris, INK)
                    c.save()
                    c.translate(px, py)
                    c.scale(ps, 1f, x, FACE_Y)
                    oval(c, x - 1.4f, FACE_Y - 2.8f, 2.8f, 5.6f, INK)
                    c.restore()
                    oval(c, x + 0.2f + px, FACE_Y - 2.6f + py, 1.6f, 1.6f, Color.WHITE)
                }
            }
            1 -> { shape(c, shutL, null, lid, 1.3f); shape(c, shutR, null, lid, 1.3f) }
            else -> { shape(c, happyL, null, lid, 1.5f); shape(c, happyR, null, lid, 1.5f) }
        }
        shape(c, nose, PINK, PINK, 0.8f)
        shape(c, mouthLine, null, INK, 0.9f)
        shape(c, whiskers, null, 0xB0FFFFFF.toInt(), 0.6f)
        val yx = yawX.get(now).toFloat(); val yy = yawY.get(now).toFloat()
        if (yx > 0.01f && yy > 0.01f) {
            c.save(); c.scale(yx, yy, 20f, 20.6f)
            oval(c, 18f, 20.6f, 4f, 4.4f, 0xFFB4485A.toInt(), INK)
            c.restore()
        }
        c.restore()

        // Лапка, якою вмивається
        val wo = washOp.get(now).toFloat()
        if (wo > 0.01f) {
            c.save(); c.translate(0f, wash.get(now).toFloat())
            oval(c, 10.5f, 23f, 6.6f, 11f, coat.light, coat.stripe, wo)
            c.restore()
        }

        // Сердечка й "z"
        val it = marks.iterator()
        while (it.hasNext()) {
            val m = it.next()
            val e = (now - m.t0) / 1600.0
            if (e >= 1) { it.remove(); continue }
            val yOff = if (e < 0.5) 2 + (-5 - 2) * (1 - cos(PI * e * 2)) / 2 else -5 + (-12 + 5) * (1 - cos(PI * (e - 0.5) * 2)) / 2
            val alpha = when { e < 1 / 3.0 -> e * 3; e < 2 / 3.0 -> 1 - (e - 1 / 3.0) * 0.6; else -> 0.8 * (1 - (e - 2 / 3.0) * 3) }
            line.style = Paint.Style.FILL
            line.color = m.color
            line.alpha = (255 * alpha.coerceIn(0.0, 1.0)).toInt()
            line.textSize = if (m.sign == "z") 11f else 10f
            line.typeface = Typeface.DEFAULT_BOLD
            c.drawText(m.sign, m.x + (if (e < 0.5) 2 * e else 2 * (1 - e)).toFloat() * 2, m.top + 11f + yOff.toFloat(), line)
            line.style = Paint.Style.STROKE
        }
        c.restore()
    }

    override fun onDetachedFromWindow() {
        hooked?.let { w -> hookedOrig?.let { w.callback = it } }; hooked = null; hookedOrig = null
        pause()
        super.onDetachedFromWindow()
    }
}
