package com.ecosystem.continuity.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.min

/**
 * Тіло острівця на планшеті. Як на ПК: форма (контур) рухається на пружинах, а вміст стоїть на місці
 * й проявляється під контуром. Над пігулкою в спокої сидить котик.
 * Кадри ідуть лише поки пружини рухаються, у спокої нічого не малюється.
 */
class IslandView(context: Context) : ViewGroup(context) {
    val cat = CatView(context)
    val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    /** Ширина вмісту (px), коли острівець розкритий */
    var contentW = 0

    /** Колір крапки стану підключення в спокої */
    var dotColor = Color.GRAY
        set(v) { field = v; invalidate() }

    var onTap: ((Float, Float) -> Unit)? = null
    var onSettled: (() -> Unit)? = null

    private val sw = IslandSpring(0.0)
    private val sh = IslandSpring(0.0)
    private val st = IslandSpring(0.0)
    private val sa = IslandSpring(0.0)
    private val d = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d
        color = Color.argb(46, 255, 255, 255)
    }
    private val rect = RectF()
    private val clip = Path()
    private var running = false
    private var lastNanos = 0L
    private var downX = 0f
    private var downY = 0f

    init {
        addView(content)
        addView(cat)
        setWillNotDraw(false)
    }

    /** Нова форма: ширина, висота, відступ зверху (px), непрозорість 0..1. Перший виклик ставить форму одразу. */
    fun morph(w: Int, h: Int, top: Int, alpha: Float, first: Boolean = false) {
        if (first) {
            sw.jump(w.toDouble()); sh.jump(h.toDouble()); st.jump(top.toDouble()); sa.jump(alpha.toDouble())
            invalidate()
            return
        }
        val opening = w.toLong() * h > sw.value * sh.value
        val time = if (opening) 0.45 else 0.38
        val bounce = if (opening) 0.28 else 0.12
        sw.to(w.toDouble(), time, bounce)
        sh.to(h.toDouble(), time, bounce)
        st.to(top.toDouble(), time, bounce)
        sa.to(alpha.toDouble(), time, 0.0)
        if (!running) {
            running = true
            lastNanos = 0L
            Choreographer.getInstance().postFrameCallback(frame)
        }
    }

    /** Поточний розмір контуру, щоб вікно не обрізало його під час руху */
    val shapeW get() = sw.value.toInt() + 1
    val shapeH get() = (st.value + sh.value).toInt() + 1

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(nanos: Long) {
            val dt = if (lastNanos == 0L) 1.0 / 60 else (nanos - lastNanos) / 1e9
            lastNanos = nanos
            sw.step(dt); sh.step(dt); st.step(dt); sa.step(dt)
            invalidate()
            if (sw.still && sh.still && st.still && sa.still) {
                running = false
                onSettled?.invoke()
            } else Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        content.measure(
            MeasureSpec.makeMeasureSpec(contentW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        cat.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        content.layout((w - content.measuredWidth) / 2, 0, (w + content.measuredWidth) / 2, content.measuredHeight)
        cat.layout((w - cat.measuredWidth) / 2, 0, (w + cat.measuredWidth) / 2, cat.measuredHeight)
    }

    override fun dispatchDraw(c: Canvas) {
        val w = sw.value.toFloat()
        val h = sh.value.toFloat()
        if (w > 1 && h > 1) {
            val left = (width - w) / 2
            val top = st.value.toFloat()
            rect.set(left, top, left + w, top + h)
            val radius = min(h / 2, 28 * d)
            val a = (255 * sa.value).toInt().coerceIn(0, 255)
            if (h > 20 * d) {                        // розкритий: скло зі світлішим верхом
                fillPaint.shader = LinearGradient(0f, top, 0f, top + h, Color.argb(a, 30, 30, 36), Color.argb(a, 12, 12, 14), Shader.TileMode.CLAMP)
            } else {
                fillPaint.shader = null
                fillPaint.color = Color.argb(a, 12, 12, 14)
            }
            c.drawRoundRect(rect, radius, radius, fillPaint)
            if (h > 20 * d) c.drawRoundRect(rect, radius, radius, edge)
            if (h <= 20 * d) {                       // у спокої: крапка стану
                fillPaint.shader = null
                fillPaint.color = dotColor
                fillPaint.alpha = (a * 1.6f).toInt().coerceIn(0, 255)
                c.drawCircle(rect.centerX(), rect.centerY(), min(h / 3, 3 * d), fillPaint)
            }
            if (content.visibility == VISIBLE && content.alpha > 0.01f) {
                clip.reset()
                clip.addRoundRect(rect, radius, radius, Path.Direction.CW)
                c.save()
                c.clipPath(clip)
                drawChild(c, content, drawingTime)
                c.restore()
            }
        }
        if (cat.visibility == VISIBLE && cat.alpha > 0.01f) drawChild(c, cat, drawingTime)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; return true }
            MotionEvent.ACTION_UP -> if (abs(e.x - downX) < 12 * d && abs(e.y - downY) < 12 * d) onTap?.invoke(e.x, e.y)
        }
        return super.onTouchEvent(e)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean = false

    /** Висота котика в px: стільки місця над пігулкою в спокої */
    val catHeight get() = cat.measuredHeight.takeIf { it > 0 } ?: (CatView.UNITS_H * d * 0.85f).toInt()
    val catWidth get() = cat.measuredWidth.takeIf { it > 0 } ?: (CatView.UNITS_W * d * 0.85f).toInt()

}
