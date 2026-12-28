package com.ecosystem.continuity.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.ColorUtils
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.random.Random

/**
 * Спрайт-лист піксельного котика (власний, його малює tools/gen_cat_sprites.py) і колір шубки:
 * п'ять умовних відтінків листа міняються на шубку точною заміною пікселів, один раз на шубку.
 */
object CatSprites {
    class Anim(val row: Int, val frames: Int, val fps: Float, val loop: Boolean, val stride: Float)

    var anims: Map<String, Anim> = emptyMap(); private set
    var fw = 58; private set
    var fh = 40; private set
    var gx = 28; private set
    var gy = 34; private set
    private var base: Bitmap? = null
    private var propsBmp: Bitmap? = null
    private val byCoat = HashMap<String, Bitmap>()

    @Synchronized
    fun load(context: Context) {
        if (base != null) return
        val am = context.applicationContext.assets
        val opt = BitmapFactory.Options().apply { inScaled = false }
        base = am.open("cat/cat.png").use { BitmapFactory.decodeStream(it, null, opt) }
        propsBmp = am.open("cat/props.png").use { BitmapFactory.decodeStream(it, null, opt) }
        val j = JSONObject(am.open("cat/cat.json").bufferedReader().use { it.readText() })
        fw = j.getInt("w"); fh = j.getInt("h"); gx = j.getInt("gx"); gy = j.getInt("gy")
        val a = j.getJSONObject("anims")
        val m = HashMap<String, Anim>()
        for (k in a.keys()) {
            val o = a.getJSONObject(k)
            m[k] = Anim(o.getInt("row"), o.getInt("frames"), o.getDouble("fps").toFloat(), o.getBoolean("loop"), o.getDouble("stride").toFloat())
        }
        anims = m
    }

    val props: Bitmap get() = propsBmp!!

    @Synchronized
    fun sheet(coat: CatView.Coat): Bitmap = byCoat.getOrPut(coat.name) {
        val src = base!!
        val w = src.width; val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val map = HashMap<Int, Int>()
        map[0xFFF3A24F.toInt()] = coat.fur
        map[0xFFD67A2B.toInt()] = coat.stripe
        map[0xFFFFF4E6.toInt()] = coat.light
        map[0xFF8CC63F.toInt()] = coat.iris
        map[0xFFAF7539.toInt()] = ColorUtils.blendARGB(coat.fur, Color.BLACK, 0.28f)
        for (i in px.indices) { val c = px[i]; if (c ushr 24 == 255) map[c]?.let { px[i] = it } }
        Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
}

/**
 * Піксельний котик на екрані поверх програм. Малюється цілими пікселями спрайта (без згладжування),
 * 12-14 кадрів на секунду, позиція зсувається на довжину кроку за цикл ходи, тож лапи не ковзають.
 * Сценки: вмивається, ганяє клубок, куняє, тягнеться до годинника, ловить метелика.
 * Малює лише поки триває сценка, дотики не ловить.
 */
class PixelCat(
    context: Context,
    private val coat: CatView.Coat,
    screenW: Int,
    private val forceKind: Int = -1,
    private val onDone: () -> Unit,
) : View(context) {
    private val dp = resources.displayMetrics.density
    private val n = max(2, (dp * 1.6f).roundToInt())          // екранних пікселів в одному пікселі спрайта
    val baseY = (dp * 52f).roundToInt()                          // де земля (низ лап) у вікні
    val heightPx = (dp * 84f).roundToInt()
    private val worldW = screenW / n
    private val islandX = worldW / 2f
    private val islandUp = (baseY - dp * 26f) / n

    private val paint = Paint().apply { isFilterBitmap = false; isAntiAlias = false; isDither = false }
    private val textPaint = Paint().apply { isAntiAlias = false; color = Color.argb(230, 150, 150, 175); typeface = android.graphics.Typeface.MONOSPACE; isFakeBoldText = true }
    private val handler = Handler(Looper.getMainLooper())

    // Стан (піксельні одиниці спрайта; up - вгору від землі)
    private var x = islandX
    private var up = islandUp
    private var face = 1
    private var anim = "sit"
    private var animT = 0f
    private var alpha = 0f
    private var time = 0f

    private var ballOn = false
    private var bx = 0f; private var bv = 0f; private var bRoll = 0f
    private var bfOn = false
    private var bfx = 0f; private var bfUp = 0f
    private val zMarks = ArrayList<Float>()

    private class Step(val begin: () -> Unit = {}, val tick: (Float) -> Boolean)
    private val queue = ArrayDeque<Step>()
    private var step: Step? = null
    private var running = false
    private var last = 0L

    private var lastKey = 0L

    // Кадри йдуть у такт екрана (Choreographer), а перемальовуємо лише коли змінився піксель, кадр чи прозорість:
    // крок за кроком рівний ритм без смикань від таймера
    private val ticker = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(nanos: Long) {
            if (!running) return
            val dt = if (last == 0L) 0.016f else ((nanos - last) / 1e9f).coerceIn(0.001f, 0.1f)
            last = nanos
            update(dt)
            val key = stateKey()
            if (key != lastKey) { lastKey = key; invalidate() }
            if (running) android.view.Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun stateKey(): Long {
        val an = CatSprites.anims[anim] ?: return 0L
        val idx = if (an.loop) ((animT * an.fps).toInt() % an.frames) else min(an.frames - 1, (animT * an.fps).toInt())
        var k = anim.hashCode().toLong()
        k = k * 31 + idx; k = k * 31 + x.roundToInt(); k = k * 31 + up.roundToInt(); k = k * 31 + face
        k = k * 31 + (alpha * 40).toInt(); k = k * 31 + (if (ballOn) bx.roundToInt() * 7 + (bRoll.toInt() and 3) else -1)
        k = k * 31 + (if (bfOn) bfx.roundToInt() * 5 + bfUp.roundToInt() + ((time * 7f).toInt() and 1) else -1)
        k = k * 31 + zMarks.size * 100 + (time * 8f).toInt().takeIf { zMarks.isNotEmpty() }.let { it ?: 0 }
        return k
    }

    fun start() {
        CatSprites.load(context)
        if (running) return
        buildScene()
        running = true; last = 0L; lastKey = 0L
        android.view.Choreographer.getInstance().postFrameCallback(ticker)
    }

    fun stop() { running = false; android.view.Choreographer.getInstance().removeFrameCallback(ticker) }
    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }

    private fun wig0() { }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun a() = CatSprites.anims[anim]!!
    private fun set(name: String) { anim = name; animT = 0f }
    private fun frames(name: String) = CatSprites.anims[name]!!.let { it.frames / it.fps }

    private fun wait(t: Float, begin: () -> Unit = {}, each: (Float) -> Unit = {}): Step {
        var e = 0f
        return Step({ e = 0f; begin() }) { dt -> e += dt; animT += dt; each(e); e >= t }
    }

    private fun play(name: String, dur: Float = frames(name), each: (Float) -> Unit = {}) = wait(dur, { set(name) }, each)

    private fun moveTo(target: () -> Float, settle: () -> Boolean = { true }): Step = Step({
        set(if (abs(target() - x) > 90f) "run" else "walk")
    }) { dt ->
        val d = target() - x
        val dist = abs(d)
        if (dist > 0.5f) face = if (d >= 0f) 1 else -1
        val an = a()
        val speed = an.stride * an.fps / an.frames
        x += sign(d) * min(speed * dt, dist)
        x = x.coerceIn(6f, worldW - 6f)
        animT += dt
        dist < 0.5f && settle()
    }

    private fun moveTo(tx: Float) = moveTo({ tx })

    private fun hop(x1: Float, up1: Float, fade: Int, from: Int, to: Int, dur: Float, peak: Float): Step {
        var e = 0f; var x0 = 0f; var u0 = 0f; var a0 = 0f
        return Step({ hopping = true; e = 0f; x0 = x; u0 = up; a0 = alpha; face = if (x1 >= x) 1 else -1; anim = "jump" }) { dt ->
            e += dt
            val t = min(1f, e / dur)
            x = lerp(x0, x1, t)
            up = lerp(u0, up1, t) + peak * 4f * t * (1f - t)
            val an = CatSprites.anims["jump"]!!
            animT = (lerp(from.toFloat(), to.toFloat(), t) + 0.01f) / an.fps
            alpha = if (fade > 0) lerp(a0, 1f, min(1f, t * 3f)) else if (fade < 0) lerp(a0, 0f, max(0f, (t - 0.45f) / 0.55f)) else alpha
            if (t >= 1f) hopping = false
            t >= 1f
        }
    }

    private var lastKind = -1

    private fun spot(): Float {
        repeat(8) {
            val v = worldW * (0.14f + Random.nextFloat() * 0.72f)
            if (abs(v - islandX) > 40f) return v
        }
        return if (islandX > worldW / 2) worldW * 0.2f else worldW * 0.8f
    }

    private fun buildScene() {
        var kind = if (forceKind >= 0) forceKind else Random.nextInt(5)
        if (forceKind < 0 && kind == lastKind) kind = (kind + 1 + Random.nextInt(4)) % 5
        if (forceKind < 0) lastKind = kind
        x = islandX; up = islandUp; alpha = 0f
        val side = if (Random.nextBoolean()) 1 else -1
        val land = (islandX + side * (30f + Random.nextFloat() * 25f)).coerceIn(12f, worldW - 12f)
        queue.add(hop(land, 0f, 1, 0, 9, 0.9f, 10f))
        when (kind) {
            0 -> groom()
            1 -> yarn()
            2 -> nap()
            3 -> clock()
            5 -> noteSwat()
            6 -> alert()
            7 -> { groom(); nap() }
            else -> butterfly()
        }
        addReturn()
    }

    private var returning = false
    private var hopping = false
    private var fleePending = false

    /** Дотик до екрана: котик не заважає й швидко тікає назад до острівця */
    fun flee() { if (!returning) fleePending = true }

    private fun addReturn() {
        // Назад: встає (чи прокидається), біжить до острівця, сідає, стрибає в нього
        var wait = 0f
        queue.add(Step({
            returning = true
            val a = anim
            if (a == "sleep" || a == "lie_down") { set("wake"); wait = frames("wake") }
            else if (a == "sit" || a == "look" || a == "groom" || a == "reach" || a == "swat" || a == "stretch") { set("stand_up"); wait = frames("stand_up") }
            else wait = 0f
        }) { dt -> animT += dt; animT >= wait })
        queue.add(moveTo({ islandX + (if (x < islandX) -5f else 5f) }))
        queue.add(play("sit_down"))
        queue.add(hop(islandX, islandUp, -1, 2, 6, 0.8f, 6f))
        queue.add(Step { _ -> running = false; handler.post { onDone() }; true })
    }

    private fun noteSwat() {
        // Сповіщення: підбігає до острівця й двічі штовхає його лапою
        queue.add(moveTo({ islandX + (if (x < islandX) -22f else 22f) }))
        queue.add(Step({ face = if (x < islandX) 1 else -1 }) { true })
        queue.add(play("sit_down"))
        queue.add(play("swat"))
        queue.add(play("sit", 0.4f))
        queue.add(play("swat"))
        queue.add(play("sit", 0.8f))
    }

    private fun alert() {
        // Дзвінок: сидить біля острівця й насторожено дивиться на нього, поки він дзвонить
        queue.add(moveTo({ islandX + (if (x < islandX) -22f else 22f) }))
        queue.add(Step({ face = if (x < islandX) 1 else -1 }) { true })
        queue.add(play("sit_down"))
        queue.add(play("look", 4.0f))
        queue.add(play("sit", 1.0f))
    }

    private fun groom() {
        queue.add(moveTo(spot()))
        queue.add(play("sit_down"))
        queue.add(play("sit", 0.8f))
        queue.add(play("look", 2.4f))
        queue.add(play("groom", 4.0f))
        queue.add(play("sit", 0.6f))
        queue.add(play("look", 1.5f))
        queue.add(play("groom", 2.0f))
        queue.add(play("sit", 1.0f))
    }

    private fun nap() {
        queue.add(moveTo(spot()))
        queue.add(play("sit_down"))
        queue.add(play("sit", 0.4f))
        queue.add(play("lie_down"))
        queue.add(play("sleep", 5.0f) { e -> if (zMarks.size < (e / 1.4f).toInt() && zMarks.size < 3) zMarks.add(time) })
        queue.add(play("wake"))
        queue.add(play("sit", 0.3f))
        queue.add(play("stretch"))
        queue.add(play("sit", 0.7f))
    }

    private fun clock() {
        // Годинник у лівому верхньому куті: підходить, сідає під ним і тягнеться лапою
        queue.add(moveTo(34f))
        queue.add(Step({ face = -1 }) { true })
        queue.add(play("sit_down"))
        queue.add(play("sit", 0.5f))
        queue.add(play("reach", 4.0f))
        queue.add(play("sit", 0.6f))
        queue.add(play("look", 1.4f))
    }

    private fun yarn() {
        queue.add(moveTo(spot()))
        queue.add(Step({
            face = if (x < worldW / 2) 1 else -1
            set("sit")
            ballOn = true; bv = 0f; bRoll = 0f
            bx = (x + face * 24f).coerceIn(14f, worldW - 14f)
        }) { dt -> animT += dt; true })
        queue.add(play("sit", 0.5f))
        queue.add(play("wiggle", 1.2f))
        repeat(2) { k ->
            var hit = false
            queue.add(play("pounce", frames("pounce")) { e ->
                if (!hit && e > 0.42f) { hit = true; bv = face * (if (k == 0) 95f else 55f) }
            })
            queue.add(moveTo({ bx - face * 18f }) { abs(bv) < 4f })
            queue.add(play("wiggle", if (k == 0) 0.9f else 0.5f))
        }
        queue.add(play("sit", 1.4f))
        queue.add(Step({}) { ballOn = false; true })
    }

    private fun butterfly() {
        val fromRight = Random.nextBoolean()
        val spotX = worldW * (0.3f + Random.nextFloat() * 0.4f)
        queue.add(moveTo(spotX))
        queue.add(play("sit_down"))
        var jumped = false
        var e = 0f
        queue.add(Step({
            set("sit"); bfOn = true; jumped = false; e = 0f
            // Метелик з'являється неподалік і пролітає повз котика (а не через увесь екран)
            bfx = (if (fromRight) x + 150f else x - 150f).coerceIn(-6f, worldW + 6f)
            bfUp = 30f
        }) { dt ->
            animT += dt; e += dt
            val dir = if (fromRight) -1f else 1f
            bfx += dir * 48f * dt
            bfUp = 28f + 6f * sin(time * 3.2f)
            if (abs(bfx - x) < 140f) { face = if (bfx >= x) 1 else -1; if (anim == "sit") set("look") }
            if (!jumped && abs(bfx - x) < 26f) { jumped = true; set("jump") }
            if (anim == "jump" && animT >= frames("jump")) set("sit")
            // Пролетів повз і віддалився або надто довго: сценка завершується
            (jumped && abs(bfx - x) > 130f) || e > 14f
        })
        queue.add(Step({ bfOn = false; set("sit") }) { true })
        queue.add(play("sit", 1.0f))
    }

    private fun update(dt: Float) {
        time += dt
        if (fleePending && !hopping && !returning) {
            fleePending = false
            queue.clear(); step = null; ballOn = false; bfOn = false; zMarks.clear()
            wig0()
            addReturn()
        }
        while (true) {
            val st = step ?: queue.removeFirstOrNull()?.also { step = it; it.begin() } ?: break
            if (st.tick(dt)) { step = null; if (!running) return } else break
        }
        if (ballOn) {
            bx += bv * dt
            bRoll += abs(bv) * dt / 3f
            bv *= exp(-dt * 1.7f)
            if (abs(bv) < 2f) bv = 0f
            if (bx < 8f) { bx = 8f; bv = abs(bv) * 0.5f } else if (bx > worldW - 8f) { bx = worldW - 8f; bv = -abs(bv) * 0.5f }
        }
    }

    override fun onDraw(c: Canvas) {
        if (alpha <= 0.01f) return
        val an = a()
        val idx = if (an.loop) ((animT * an.fps).toInt() % an.frames) else min(an.frames - 1, (animT * an.fps).toInt())
        val fw = CatSprites.fw; val fh = CatSprites.fh
        val px = x.roundToInt(); val py = up.roundToInt()
        paint.alpha = (alpha * 255).toInt().coerceIn(0, 255)
        // Клубок і метелик
        if (ballOn) {
            val f = ((bRoll.toInt() % 4) + 4) % 4
            val l = ((bx.roundToInt() - 6) * n)
            c.drawBitmap(CatSprites.props, Rect(f * 12, 0, f * 12 + 12, 12), Rect(l, baseY - 11 * n, l + 12 * n, baseY + n), paint)
        }
        if (bfOn) {
            val f = 4 + ((time * 7f).toInt() % 2)
            val l = ((bfx.roundToInt() - 6) * n)
            val t = baseY - ((bfUp.roundToInt() + 6) * n)
            c.drawBitmap(CatSprites.props, Rect(f * 12, 0, f * 12 + 12, 12), Rect(l, t, l + 12 * n, t + 12 * n), paint)
        }
        val src = Rect(idx * fw, an.row * fh, idx * fw + fw, an.row * fh + fh)
        val left = (px - CatSprites.gx) * n
        val top = baseY - (CatSprites.gy + py) * n
        val dst = Rect(left, top, left + fw * n, top + fh * n)
        val save = c.save()
        if (face < 0) c.scale(-1f, 1f, (px * n).toFloat(), 0f)
        c.drawBitmap(CatSprites.sheet(coat), src, dst, paint)
        c.restoreToCount(save)
        if (zMarks.isNotEmpty()) {
            textPaint.textSize = (5 * n).toFloat()
            val it = zMarks.iterator()
            while (it.hasNext()) {
                val t0 = it.next(); val age = time - t0
                if (age > 2.8f) { it.remove(); continue }
                textPaint.alpha = ((1f - age / 2.8f) * 230).toInt()
                c.drawText("z", (px + 12 * face) * n + age * 4f * n, baseY - (26f + age * 6f) * n, textPaint)
            }
        }
    }
}
