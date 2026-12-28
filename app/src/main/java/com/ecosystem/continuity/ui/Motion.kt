package com.ecosystem.continuity.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** М'які кольорові плями під скляними картками. Нерухомі, тому нічого не коштують. */
@Composable
fun GlassBackground(content: @Composable BoxScope.() -> Unit) {
    val base = MaterialTheme.colorScheme.background
    val strength = if (isSystemInDarkTheme()) 0.30f else 0.34f
    Box(
        modifier = Modifier.fillMaxSize().drawWithCache {
            fun spot(color: Color, x: Float, y: Float, size: Float) = Brush.radialGradient(
                listOf(color.copy(alpha = strength), color.copy(alpha = 0f)),
                Offset(this.size.width * x, this.size.height * y), this.size.width * size
            )
            val spots = listOf(
                spot(Tint.Green, 0.05f, 0.10f, 0.95f), spot(Tint.Blue, 1.0f, 0.38f, 0.95f), spot(Tint.Violet, 0.10f, 0.88f, 1.0f)
            )
            onDrawBehind {
                drawRect(base)
                spots.forEach { drawRect(it) }
            }
        },
        content = content
    )
}

/** Блиск по краю скла: світло згори зліва, слабший відсвіт навпроти. */
@Composable
fun Modifier.glassEdge(shape: Shape): Modifier {
    val top = if (isSystemInDarkTheme()) 0.42f else 1f
    val edge = remember(top) {
        Brush.linearGradient(
            0f to Color.White.copy(alpha = top), 0.35f to Color.White.copy(alpha = top * 0.2f),
            0.7f to Color.White.copy(alpha = top * 0.1f), 1f to Color.White.copy(alpha = top * 0.55f)
        )
    }
    return border(1.dp, edge, shape)
}

/** Кут, що під пальцем стає гострішим і пружно повертається. */
@Composable
fun pressCorner(source: InteractionSource, rest: Dp): Dp {
    val pressed by source.collectIsPressedAsState()
    val corner by animateDpAsState(
        if (pressed) rest * 0.45f else rest,
        spring(dampingRatio = if (pressed) 1f else 0.45f, stiffness = if (pressed) 1800f else 500f), label = "corner"
    )
    return corner.coerceAtLeast(0.dp)
}

/** Елементи з'являються один за одним, піднімаючись на місце. Лише раз, коли екран відкрили. */
@Composable
fun Modifier.appear(order: Int): Modifier {
    var done by rememberSaveable { mutableStateOf(false) }
    val part = remember { Animatable(if (done) 1f else 0f) }
    LaunchedEffect(Unit) {
        part.animateTo(1f, tween(420, delayMillis = order * 45, easing = FastOutSlowInEasing))
        done = true
    }
    return graphicsLayer {
        alpha = part.value
        translationY = (1f - part.value) * 28.dp.toPx()
    }
}

/** Хвиляста смужка, як у новому Android. Рухається, лише поки щось передається. */
@Composable
fun WavyProgress(progress: Float, color: Color, modifier: Modifier = Modifier) {
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    val part by animateFloatAsState(progress.coerceIn(0f, 1f), tween(300), label = "progress")
    val phase by rememberInfiniteTransition(label = "wave").animateFloat(
        0f, (2 * PI).toFloat(), infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "phase"
    )
    val wave = remember { Path() }
    Canvas(modifier.fillMaxWidth().height(14.dp)) {
        val thick = 4.dp.toPx()
        val high = 3.dp.toPx()
        val long = 30.dp.toPx()
        val y = size.height / 2
        val left = thick / 2
        val right = size.width - thick / 2
        val end = left + (right - left) * part
        val gap = thick * 2
        if (end + gap < right) drawLine(track, Offset(end + gap, y), Offset(right, y), thick, StrokeCap.Round)
        if (part <= 0f) return@Canvas
        wave.reset()
        wave.moveTo(left, y)
        var x = left
        while (x < end) {
            val calm = min(1f, min(x - left, end - x) / (long / 2))   // біля кінців хвиля вщухає
            wave.lineTo(x, y + high * calm * sin(x / long * 2 * PI.toFloat() - phase))
            x += 3f
        }
        wave.lineTo(end, y)
        drawPath(wave, color, style = Stroke(thick, cap = StrokeCap.Round))
    }
}

/** Заокруглення, спільне для карток. */
val CardShape = RoundedCornerShape(24.dp)
