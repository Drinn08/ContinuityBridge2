package com.ecosystem.continuity.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.Choreographer
import android.view.View
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Котик збоку, що справді ходить: чотири лапи з двох суглобів, послідовність кроків лівий зад, лівий перед,
 * правий зад, правий перед (як у справжнього кота: крок, а не підстрибування), вага тіла гойдається
 * в такт, хвіст хвилею. Пози (стоїть, сидить, присів, лежить, потягується) плавно переходять одна в одну
 * з наростанням і затуханням, а перед рухом є підготовка (присів перед стрибком і перед кидком).
 * Усе малюється власним кадром лише поки триває сценка, вікно на весь екран, дотики не ловить.
 */
class CatWalker(
    context: Context,
    coat: CatView.Coat,
    private val screenW: Int,
    private val baseY: Float,
    islandX: Float,
    islandY: Float,
    private val onDone: () -> Unit,
) : View(context) {
    private val dp = resources.displayMetrics.density
    private val s = dp * 1.3f
    private val worldW = screenW / s
    private val islandU = islandX / s
    private val islandYu = (islandY - baseY) / s

    private val fur = coat.fur
    private val stripe = coat.stripe
    private val light = coat.light
    private val iris = coat.iris
    private val far = ColorUtils.blendARGB(coat.fur, Color.BLACK, 0.28f)
    private val ink = 0xFF2B2430.toInt()
    private val pink = 0xFFF08FA0.toInt()
    private val rimColor = Color.argb(215, 255, 255, 255)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    // ===== Стан у світі (одиниці малюнка, земля y = 0, вгору мінус) =====
    private var x = islandU
    private var yOff = islandYu
    private var scale = 0.5f
    private var alpha = 0f
    private var face = 1f
    private var faceF = 1f
    private var gait = 0f
    private var walkAmt = 0f
    private var walkTarget = 0f
    private var speed = 0f
    private var time = 0f
    private var wig = 0f

    // Поза: hip x,y, shoulder x,y, чотири стопи (LF, RF, LH, RH), хвіст: кут, розмах, частота, вигин
    private class Pose(val v: FloatArray)
    private fun pose(hx: Float, hy: Float, sx: Float, sy: Float, f: FloatArray, tail: Float, amp: Float, freq: Float, curl: Float) =
        Pose(floatArrayOf(hx, hy, sx, sy, f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], tail, amp, freq, curl))

    private val STAND = pose(-9f, -16.5f, 9f, -16.5f, floatArrayOf(10f, 0f, 7f, 0f, -8f, 0f, -11f, 0f), PI.toFloat() + 0.75f, 0.28f, 2.2f, 0.05f)
    private val SIT = pose(-9f, -8f, 5f, -17.5f, floatArrayOf(8f, 0f, 11f, 0f, -2f, 0f, -5f, 0f), PI.toFloat() - 0.6f, 0.16f, 1.6f, 0.12f)
    private val CROUCH = pose(-10f, -15f, 8f, -8.5f, floatArrayOf(14f, 0f, 17f, 0f, -7f, 0f, -10f, 0f), PI.toFloat() + 0.1f, 0.55f, 9f, 0f)
    private val LOAF = pose(-10f, -8.5f, 8f, -9.5f, floatArrayOf(15f, 0f, 18f, 0f, -3f, 0f, -6f, 0f), PI.toFloat() - 0.5f, 0.1f, 1.2f, 0.22f)
    private val BOW = pose(-10f, -21f, 9f, -8f, floatArrayOf(17f, 0f, 20f, 0f, -9f, 0f, -12f, 0f), PI.toFloat() + 1.1f, 0.22f, 2.5f, 0f)
    private val AIR = pose(-9f, -13f, 9f, -13f, floatArrayOf(15f, -6f, 18f, -4f, -12f, -5f, -9f, -6f), PI.toFloat() + 0.3f, 0.1f, 3f, 0f)
    private val LUNGE = pose(-6f, -17f, 14f, -14f, floatArrayOf(22f, -2f, 18f, -6f, -12f, -1f, -8f, -2f), PI.toFloat() + 0.25f, 0.2f, 4f, 0f)

    private val cur = FloatArray(16).also { STAND.v.copyInto(it) }
    private val tgt = FloatArray(16).also { STAND.v.copyInto(it) }
    private var tau = 0.14f
    private fun setPose(p: Pose, t: Float = 0.14f) { p.v.copyInto(tgt); tau = t }

    // Лапа, яку веде сценка (ніби вмивається чи б'є): вага, мета
    private val ow = FloatArray(4)
    private val owT = FloatArray(4)
    private val ox = FloatArray(4)
    private val oy = FloatArray(4)

    // Голова, очі, вуха
    private var lookX = 0f; private var lookXT = 0f
    private var lookY = 0f; private var lookYT = 0f
    private var headDown = 0f; private var headDownT = 0f
    private var closed = 0f; private var closedT = 0f
    private var nextBlink = 1.2f
    private var blinkEnd = 0f
    private var earKick = 0f
    private var breathAmp = 1f

    // Клубок
    private var ballOn = false
    private var bx = 0f; private var bv = 0f; private var bs = 0f; private var brot = 0f
    private val zMarks = ArrayList<Float>()

    // ===== Сценарій =====
    private class Step(val begin: () -> Unit = {}, val tick: (Float) -> Boolean)
    private val queue = ArrayDeque<Step>()
    private var step: Step? = null
    private var running = false
    private var lastNanos = 0L

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(nanos: Long) {
            if (!running) return
            val dt = if (lastNanos == 0L) 0.016f else ((nanos - lastNanos) / 1e9f).coerceIn(0.001f, 0.05f)
            lastNanos = nanos
            update(dt)
            invalidate()
            if (running) Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun start() {
        if (running) return
        buildScene()
        running = true
        lastNanos = 0L
        Choreographer.getInstance().postFrameCallback(frame)
    }

    fun stop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(frame)
    }

    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun ease(cur: Float, to: Float, dt: Float, tc: Float) = cur + (to - cur) * (1f - exp(-dt / tc))

    private fun wait(t: Float, begin: () -> Unit = {}, each: (Float, Float) -> Unit = { _, _ -> }): Step {
        var e = 0f
        return Step({ e = 0f; begin() }) { dt -> e += dt; each(e, dt); e >= t }
    }

    private fun holdPose(p: Pose, t: Float, tc: Float = 0.14f, each: (Float, Float) -> Unit = { _, _ -> }) =
        wait(t, { setPose(p, tc) }, each)

    private fun walkTo(target: () -> Float, vmax: Float = 52f, settle: () -> Boolean = { true }): Step = Step({
        setPose(STAND, 0.2f)
        walkTarget = 1f
    }) { dt ->
        val d = target() - x
        val dist = abs(d)
        if (dist > 0.6f) face = if (d >= 0f) 1f else -1f
        val vt = if (dist < 0.6f) 0f else vmax * min(1f, 0.28f + dist / 26f)
        speed = ease(speed, vt, dt, 0.22f)
        x += sign(d) * min(speed * dt, dist)
        x = x.coerceIn(6f, worldW - 6f)
        gait += speed * dt / 20f
        if (dist < 0.6f && settle()) { speed = 0f; walkTarget = 0f; true } else false
    }

    private fun walkTo(tx: Float, vmax: Float = 52f) = walkTo({ tx }, vmax)

    /** Стрибок із поточного місця: парабола, масштаб і прозорість */
    private fun hop(x1: Float, y1: Float, s1: Float, a1: Float, dur: Float, peak: Float): Step {
        var e = 0f; var x0 = 0f; var y0 = 0f; var s0 = 0f; var a0 = 0f
        return Step({
            e = 0f; x0 = x; y0 = yOff; s0 = scale; a0 = alpha
            face = if (x1 >= x) 1f else -1f
            setPose(AIR, 0.08f); walkTarget = 0f; speed = 0f
        }) { dt ->
            e += dt
            val t = min(1f, e / dur)
            x = lerp(x0, x1, t)
            yOff = lerp(y0, y1, t) - peak * 4f * t * (1f - t)
            scale = lerp(s0, s1, t)
            alpha = if (a1 > a0) lerp(a0, a1, min(1f, t * 3f)) else lerp(a0, a1, max(0f, (t - 0.45f) / 0.55f))
            t >= 1f
        }
    }

    private fun spot(): Float {
        repeat(8) {
            val v = worldW * (0.14f + Random.nextFloat() * 0.72f)
            if (abs(v - islandU) > 50f) return v
        }
        return if (islandU > worldW / 2) worldW * 0.2f else worldW * 0.8f
    }

    private fun buildScene() {
        var kind = Random.nextInt(4)
        if (kind == lastKind) kind = (kind + 1 + Random.nextInt(3)) % 4
        lastKind = kind
        x = islandU; yOff = islandYu; scale = 0.5f; alpha = 0f
        val side = if (Random.nextBoolean()) 1f else -1f
        val land = (islandU + side * (34f + Random.nextFloat() * 26f)).coerceIn(10f, worldW - 10f)
        queue.add(hop(land, 0f, 1f, 1f, 0.7f, 10f))
        queue.add(holdPose(CROUCH, 0.18f, 0.05f))     // присів на приземленні
        when (kind) {
            0 -> groomScene()
            1 -> yarnScene()
            2 -> napScene()
            else -> clockScene()
        }
        // Назад до острівця: іде, присідає перед стрибком і стрибає в острівець
        queue.add(walkTo({ islandU + (if (x < islandU) -9f else 9f) }, 56f))
        queue.add(holdPose(CROUCH, 0.32f, 0.12f) { _, _ -> look(0f, 0.6f, 0f) })
        queue.add(hop(islandU, islandYu, 0.45f, 0f, 0.75f, 9f))
        queue.add(Step { _ -> true.also { running = false; post { onDone() } } })
    }

    private fun look(lx: Float, ly: Float, down: Float) { lookXT = lx; lookYT = ly; headDownT = down }
    private fun twitch() { earKick = 1f }

    private fun groomScene() {
        queue.add(walkTo(spot()))
        queue.add(holdPose(SIT, 0.7f, 0.25f))
        queue.add(wait(2.2f, { twitch() }) { e, _ -> look(sin(e * 1.7f), 0.2f * sin(e * 0.9f), 0f); if (e in 1.0f..1.1f) twitch() })
        repeat(2) {
            queue.add(wait(2.4f, { owT[0] = 1f }) { e, _ ->
                val mouthX = cur[2] + 12.8f
                val mouthY = cur[3] - 6.5f + headDown * 7f + 4f
                ox[0] = mouthX; oy[0] = mouthY + sin(e * 9f) * 1.1f
                look(0.2f, -0.2f, 0.65f + 0.1f * sin(e * 9f))
            })
            queue.add(wait(0.6f, { owT[0] = 0f; look(0f, 0f, 0f) }))
        }
        queue.add(wait(1.4f) { e, _ -> look(sin(e * 2.2f) * 0.8f, 0f, 0f) })
    }

    private fun napScene() {
        queue.add(walkTo(spot()))
        queue.add(holdPose(SIT, 0.5f, 0.22f))
        queue.add(holdPose(LOAF, 1.0f, 0.4f) { _, _ -> look(0f, 0f, 0.3f) })
        queue.add(wait(4.2f, { closedT = 1f; breathAmp = 2.2f }) { e, _ ->
            look(0f, 0f, 0.35f)
            if (e > 0.7f && zMarks.size < (e / 1.2f).toInt() && zMarks.size < 3) zMarks.add(time)
            if (e in 2.3f..2.4f) twitch()
        })
        queue.add(wait(0.5f, { closedT = 0f; breathAmp = 1f; look(0f, 0.2f, 0f); twitch() }))
        queue.add(holdPose(SIT, 0.5f, 0.25f))
        queue.add(holdPose(BOW, 1.5f, 0.35f) { _, _ -> look(0f, 0.4f, 0f) })   // потягується, зад угору
        queue.add(holdPose(STAND, 0.5f, 0.3f))
    }

    private fun clockScene() {
        // Іде до годинника в лівому верхньому куті, сідає під ним і тягнеться лапою
        queue.add(walkTo(52f))
        queue.add(Step({ face = -1f }) { true })
        queue.add(holdPose(SIT, 0.7f, 0.25f) { _, _ -> look(-0.6f, 1f, 0f) })
        queue.add(wait(3.4f, { owT[0] = 1f }) { e, _ ->
            look(-0.5f, 1f, 0f)
            val tap = max(0f, sin(e * 5.5f))
            ox[0] = 15f + tap * 4f; oy[0] = -27f - tap * 2f
        })
        queue.add(wait(0.5f, { owT[0] = 0f; twitch() }) { _, _ -> look(0f, 0.4f, 0f) })
        queue.add(wait(1.0f) { e, _ -> look(sin(e * 2f) * 0.7f, 0f, 0f) })
    }

    private fun yarnScene() {
        queue.add(walkTo(spot()))
        queue.add(holdPose(STAND, 0.25f))
        queue.add(Step({
            ballOn = true; bs = 0f; bv = 0f; brot = 0f
            bx = (x + face * 30f).coerceIn(14f, worldW - 14f)
            look(face * 0.9f, -0.2f, 0.2f)
        }) { dt -> bs = min(1f, bs + dt * 3.2f); bs >= 1f })
        // Підкрадається: присів, дивиться на клубок, крутить задом
        queue.add(holdPose(CROUCH, 1.1f, 0.18f) { e, _ ->
            wig = sin(e * 22f) * 1.3f * min(1f, e * 2f)
            look(0.9f, -0.4f, 0.4f)
        })
        queue.add(Step({ wig = 0f }) { true })
        repeat(2) { n ->
            val power = if (n == 0) 100f else 62f
            queue.add(wait(0.42f, { setPose(LUNGE, 0.06f); owT[0] = 1f; x += face * 4f }) { e, _ ->
                // замах лапою назад і різкий удар уперед
                val hit = e > 0.12f
                ox[0] = if (hit) 24f else 8f; oy[0] = if (hit) -3f else -11f
                if (hit && !swung) { swung = true; bv = face * power }
            })
            queue.add(Step({ swung = false; owT[0] = 0f; setPose(STAND, 0.25f); look(face, 0f, 0f) }) { true })
            queue.add(walkTo({ bx - face * 19f }, 78f) { abs(bv) < 6f })
            queue.add(holdPose(CROUCH, if (n == 0) 0.7f else 0.5f, 0.16f) { e, _ ->
                wig = sin(e * 20f) * 1.1f
                look(face * 0.9f, -0.4f, 0.4f)
            })
            queue.add(Step({ wig = 0f }) { true })
        }
        queue.add(holdPose(SIT, 1.5f, 0.3f) { e, _ -> look(face * (0.8f - 0.4f * sin(e * 2f)), -0.2f, 0.2f) })
        queue.add(Step({}) { dt -> bs = max(0f, bs - dt * 3f); if (bs <= 0f) { ballOn = false; true } else false })
    }

    private var swung = false

    // ===== Рух кожен кадр =====
    private fun update(dt: Float) {
        time += dt
        while (true) {
            val st = step ?: queue.removeFirstOrNull()?.also { step = it; it.begin() } ?: break
            if (st.tick(dt)) { step = null; if (!running) return } else break
        }
        val k = 1f - exp(-dt / tau)
        for (i in 0 until 16) cur[i] += (tgt[i] - cur[i]) * k
        walkAmt = ease(walkAmt, walkTarget, dt, 0.2f)
        faceF = ease(faceF, face, dt, 0.07f)
        lookX = ease(lookX, lookXT, dt, 0.18f); lookY = ease(lookY, lookYT, dt, 0.18f)
        headDown = ease(headDown, headDownT, dt, 0.22f)
        for (i in 0 until 4) ow[i] = ease(ow[i], owT[i], dt, 0.1f)
        earKick *= exp(-dt * 5f)
        // Моргає сам, якщо не заплющений навмисно
        if (closedT < 0.5f) {
            if (time > nextBlink) { blinkEnd = time + 0.13f; nextBlink = time + 2f + Random.nextFloat() * 3.5f }
            closed = ease(closed, if (time < blinkEnd) 1f else 0f, dt, 0.035f)
        } else closed = ease(closed, 1f, dt, 0.5f)
        if (ballOn) {
            bx += bv * dt
            bv *= exp(-dt * 1.7f)
            if (bx < 10f) { bx = 10f; bv = abs(bv) * 0.5f } else if (bx > worldW - 10f) { bx = worldW - 10f; bv = -abs(bv) * 0.5f }
            brot += bv * dt / 4f
        }
    }

    // ===== Малювання =====
    private var kx = 0f; private var ky = 0f; private var fxo = 0f; private var fyo = 0f

    private fun ik(hx: Float, hy: Float, tx: Float, ty: Float, l1: Float, l2: Float, sgn: Float) {
        val dx = tx - hx; val dy = ty - hy
        val d = sqrt(dx * dx + dy * dy).coerceAtLeast(0.001f)
        val dd = d.coerceIn(abs(l1 - l2) + 0.05f, l1 + l2 - 0.05f)
        val ux = dx / d; val uy = dy / d
        fxo = hx + ux * dd; fyo = hy + uy * dd
        val a = acos(((l1 * l1 + dd * dd - l2 * l2) / (2f * l1 * dd)).coerceIn(-1f, 1f)) * sgn
        val ca = cos(a); val sa = sin(a)
        kx = hx + (ux * ca - uy * sa) * l1
        ky = hy + (ux * sa + uy * ca) * l1
    }

    private val footX = FloatArray(4)
    private val footY = FloatArray(4)
    private val anchors = floatArrayOf(10f, 7f, -8f, -11f)
    private val offsets = floatArrayOf(0.25f, 0.75f, 0f, 0.5f)

    private fun solveFeet() {
        for (i in 0 until 4) {
            var fx = cur[4 + i * 2]; var fy = cur[5 + i * 2]
            if (walkAmt > 0.01f) {
                val p = (gait + offsets[i]) % 1f
                val wx: Float; val wy: Float
                if (p < 0.6f) { val u = p / 0.6f; wx = anchors[i] + 6f * (1f - 2f * u); wy = 0f }
                else { val u = (p - 0.6f) / 0.4f; val e = u * u * (3f - 2f * u); wx = anchors[i] + 6f * (-1f + 2f * e); wy = -5f * sin(u * PI.toFloat()) }
                fx = lerp(fx, wx, walkAmt); fy = lerp(fy, wy, walkAmt)
            }
            if (ow[i] > 0.01f) { fx = lerp(fx, ox[i], ow[i]); fy = lerp(fy, oy[i], ow[i]) }
            footX[i] = fx; footY[i] = fy
        }
    }

    override fun onDraw(c: Canvas) {
        if (alpha <= 0.01f) return
        val layer = if (alpha < 0.99f) c.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (alpha * 255).toInt()) else c.save()
        if (ballOn) drawBall(c)
        solveFeet()
        c.save()
        c.translate(x * s, baseY + yOff * s)
        c.scale(faceF * scale * s, scale * s)
        // Тінь на землі
        fill.color = Color.argb(46, 0, 0, 0)
        c.drawOval(-15f, -1.4f, 17f, 1.8f, fill)
        drawCat(c, true)
        drawCat(c, false)
        c.restore()
        // Літери "z" над сплячим котиком
        if (zMarks.isNotEmpty()) {
            fill.color = Color.argb(220, 120, 120, 140); fill.textSize = 11f * dp
            val it = zMarks.iterator()
            while (it.hasNext()) {
                val t0 = it.next()
                val age = time - t0
                if (age > 2.6f) { it.remove(); continue }
                fill.alpha = ((1f - age / 2.6f) * 220).toInt()
                c.drawText("z", (x + 12f * face) * s + age * 6f * dp, baseY - (30f + age * 9f) * s, fill)
            }
        }
        c.restoreToCount(layer)
    }

    private fun drawBall(c: Canvas) {
        val r = 4.2f * s * bs
        val cx = bx * s; val cy = baseY - 4.2f * s * bs
        pen.style = Paint.Style.STROKE; pen.strokeWidth = 2f * dp; pen.color = rimColor
        fill.color = 0xFFE5566B.toInt()
        c.drawCircle(cx, cy, r + 1f * dp, pen.apply { style = Paint.Style.FILL })
        pen.style = Paint.Style.STROKE
        c.drawCircle(cx, cy, r, fill)
        pen.strokeWidth = 1.1f * dp; pen.color = 0xFFFFC4CC.toInt()
        c.save(); c.rotate(Math.toDegrees(brot.toDouble()).toFloat(), cx, cy)
        c.drawArc(cx - r * 0.75f, cy - r * 0.75f, cx + r * 0.75f, cy + r * 0.75f, 20f, 130f, false, pen)
        c.drawArc(cx - r * 0.45f, cy - r * 0.9f, cx + r * 0.95f, cy + r * 0.5f, 200f, 120f, false, pen)
        c.restore()
        // Тінь
        fill.color = Color.argb(40, 0, 0, 0)
        c.drawOval(cx - r, baseY - 0.8f * dp, cx + r, baseY + 1.2f * dp, fill)
    }

    private fun shape(c: Canvas, outline: Boolean, color: Int, draw: (Paint) -> Unit) {
        if (outline) { pen.style = Paint.Style.STROKE; pen.strokeWidth = 2.6f; pen.color = rimColor; draw(pen) }
        else { fill.style = Paint.Style.FILL; fill.color = color; draw(fill) }
    }

    private fun limb(c: Canvas, outline: Boolean, color: Int, w: Float, x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float) {
        path.reset(); path.moveTo(x0, y0); path.lineTo(x1, y1); path.lineTo(x2, y2)
        pen.style = Paint.Style.STROKE
        if (outline) { pen.strokeWidth = w + 2.6f; pen.color = rimColor } else { pen.strokeWidth = w; pen.color = color }
        c.drawPath(path, pen)
    }

    private fun drawLeg(c: Canvas, outline: Boolean, i: Int, hipX: Float, hipY: Float, front: Boolean, color: Int, paw: Int) {
        ik(hipX, hipY, footX[i], footY[i], if (front) 7.5f else 9f, if (front) 8.5f else 8f, if (front) 1f else -1f)
        limb(c, outline, color, if (front) 3.7f else 4.3f, hipX, hipY, kx, ky, fxo, fyo)
        if (!outline) { fill.style = Paint.Style.FILL; fill.color = paw; c.drawOval(fxo - 2.5f, fyo - 1.7f, fxo + 3f, fyo + 0.9f, fill) }
        else { pen.strokeWidth = 2.4f; pen.color = rimColor; c.drawOval(fxo - 2.5f, fyo - 1.7f, fxo + 3f, fyo + 0.9f, pen) }
    }

    private fun drawCat(c: Canvas, outline: Boolean) {
        val bob = sin(gait * 2f * PI.toFloat() * 2f) * 0.8f * walkAmt
        val hx = cur[0] + wig; val hy = cur[1] + bob * 0.6f
        val sx = cur[2]; val sy = cur[3] - bob * 0.4f
        val breathe = 1f + 0.03f * breathAmp * sin(time * 2.6f)

        // Хвіст
        val n = 8
        var tx = hx - 6f; var ty = hy - 1.5f
        path.reset(); path.moveTo(tx, ty)
        val tail = cur[12]; val amp = cur[13]; val freq = cur[14]; val curl = cur[15]
        val tailPts = FloatArray(n * 2)
        for (i in 0 until n) {
            val ang = tail + i * curl + sin(time * freq - i * 0.6f + gait * 6f * walkAmt) * amp * (0.3f + i.toFloat() / n)
            tx += cos(ang) * 3.1f; ty += sin(ang) * 3.1f
            tailPts[i * 2] = tx; tailPts[i * 2 + 1] = ty
            path.lineTo(tx, ty)
        }
        pen.style = Paint.Style.STROKE
        if (outline) { pen.strokeWidth = 7f; pen.color = rimColor; c.drawPath(path, pen) }
        else {
            var px = hx - 6f; var py = hy - 1.5f
            for (i in 0 until n) {
                pen.strokeWidth = 4.6f - i * 0.25f
                pen.color = if (i % 2 == 1 || i == n - 1) stripe else fur
                c.drawLine(px, py, tailPts[i * 2], tailPts[i * 2 + 1], pen)
                px = tailPts[i * 2]; py = tailPts[i * 2 + 1]
            }
        }

        // Дальні лапи
        drawLeg(c, outline, 3, hx + 1.5f, hy + 3f, false, far, far)
        drawLeg(c, outline, 1, sx + 0.5f, sy + 3f, true, far, far)

        // Тулуб
        val mx = (hx + sx) / 2f; val my = (hy + sy) / 2f
        val len = sqrt((sx - hx) * (sx - hx) + (sy - hy) * (sy - hy))
        val rx = len / 2f + 8f; val ry = 8.2f * breathe
        c.save(); c.translate(mx, my); c.rotate(Math.toDegrees(atan2((sy - hy).toDouble(), (sx - hx).toDouble())).toFloat())
        shape(c, outline, fur) { c.drawOval(-rx, -ry, rx, ry, it) }
        if (!outline) {
            fill.color = light; c.drawOval(-rx * 0.78f, ry * 0.0f, rx * 0.78f, ry * 0.98f, fill)
            pen.color = stripe; pen.strokeWidth = 1.6f
            for (k in -2..2) c.drawLine(k * 4.4f, -ry + 0.3f, k * 4.4f + 0.8f, -ry * 0.25f, pen)
        }
        c.restore()
        // Стегно
        shape(c, outline, fur) { c.drawCircle(hx + 0.8f, hy + 1.5f, 6.6f, it) }
        if (!outline) { pen.color = stripe; pen.strokeWidth = 1.5f; c.drawLine(hx - 3.2f, hy - 1.5f, hx - 1.5f, hy + 2.5f, pen) }

        // Ближні лапи
        drawLeg(c, outline, 2, hx + 0.5f, hy + 3f, false, fur, light)
        drawLeg(c, outline, 0, sx - 1f, sy + 3.2f, true, fur, light)

        // Шия й голова
        val hdx = sx + 8.5f + lookX * 1.4f
        val hdy = sy - 6.5f + headDown * 7f - lookY * 3.4f + bob * 0.3f
        limb(c, outline, fur, 8.6f, sx + 1f, sy - 1f, (sx + hdx) / 2f, (sy + hdy) / 2f + 1f, hdx - 2f, hdy + 3f)
        val ek = sin(time * 38f) * earKick * 2.2f
        // Вуха (далеке й ближнє)
        for (e in 0..1) {
            val ex = if (e == 0) hdx + 2f else hdx - 2.4f
            val col = if (e == 0) far else fur
            path.reset()
            path.moveTo(ex - 3.4f, hdy - 4.2f)
            path.lineTo(ex + (if (e == 0) 1.6f else -0.4f) + ek, hdy - 11.2f + abs(ek) * 0.3f)
            path.lineTo(ex + 3.6f, hdy - 4.6f)
            path.close()
            shape(c, outline, col) { c.drawPath(path, it) }
            if (!outline && e == 1) {
                path.reset(); path.moveTo(ex - 2f, hdy - 5f); path.lineTo(ex - 0.2f + ek * 0.6f, hdy - 9.2f); path.lineTo(ex + 1.9f, hdy - 5.2f); path.close()
                fill.color = pink; fill.alpha = 170; c.drawPath(path, fill); fill.alpha = 255
            }
        }
        shape(c, outline, fur) { c.drawOval(hdx - 7.8f, hdy - 6.8f, hdx + 7.8f, hdy + 6.6f, it) }
        if (outline) return
        // Смужки на лобі
        pen.color = stripe; pen.strokeWidth = 1.3f
        c.drawLine(hdx - 0.5f, hdy - 6.6f, hdx - 0.5f, hdy - 3.4f, pen)
        c.drawLine(hdx - 3.4f, hdy - 6.2f, hdx - 2.8f, hdy - 3.8f, pen)
        c.drawLine(hdx + 2.4f, hdy - 6.2f, hdx + 1.8f, hdy - 3.8f, pen)
        // Мордочка, ніс, рот, вуса
        fill.color = light; c.drawOval(hdx + 2.6f, hdy + 0.2f, hdx + 9.6f, hdy + 5.8f, fill)
        fill.color = pink; path.reset(); path.moveTo(hdx + 8.2f, hdy + 0.9f); path.lineTo(hdx + 10.6f, hdy + 1.2f); path.lineTo(hdx + 9.4f, hdy + 2.8f); path.close(); c.drawPath(path, fill)
        pen.color = ink; pen.strokeWidth = 0.7f
        c.drawLine(hdx + 9.4f, hdy + 2.8f, hdx + 9.2f, hdy + 4.0f, pen)
        pen.color = Color.argb(130, 43, 36, 48); pen.strokeWidth = 0.55f
        c.drawLine(hdx + 8f, hdy + 3.4f, hdx + 14f, hdy + 1.6f, pen)
        c.drawLine(hdx + 8f, hdy + 4.2f, hdx + 14f, hdy + 5.4f, pen)
        // Очі
        for (e in 0..1) {
            val ex = if (e == 0) hdx + 5.6f else hdx + 1.7f
            val ey = hdy - 0.9f
            val ery = 2.7f * (1f - closed) + 0.12f
            if (closed > 0.8f) {
                pen.color = ink; pen.strokeWidth = 0.9f
                path.reset(); path.moveTo(ex - 1.9f, ey); path.quadTo(ex, ey + 1.6f, ex + 1.9f, ey); c.drawPath(path, pen)
            } else {
                fill.color = iris; c.drawOval(ex - 2f, ey - ery, ex + 2f, ey + ery, fill)
                fill.color = ink; val px = ex + lookX * 0.7f
                c.drawOval(px - 0.7f - 0.3f * headDown, ey - ery * 0.8f, px + 0.7f + 0.3f * headDown, ey + ery * 0.8f, fill)
                fill.color = Color.WHITE; c.drawCircle(ex - 0.6f, ey - ery * 0.45f, 0.55f, fill)
            }
        }
    }

    companion object { private var lastKind = -1 }
}
