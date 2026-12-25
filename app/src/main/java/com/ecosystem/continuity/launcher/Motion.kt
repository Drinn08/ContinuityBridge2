package com.ecosystem.continuity.launcher

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring

/**
 * Усі пружини лаунчера в одному місці (див. docs/catpix-spec.md). Чисел руху по коду не розкидаємо.
 * stiffness = (2π / response)².
 */
internal object Motion {
    /** Натискання: scale 0.93. */
    const val PressScale = 0.93f
    val press: SpringSpec<Float> = spring(dampingRatio = 1f, stiffness = 1400f)
    /** Папки, меню, спливні панелі: з легким розгоном на появі. */
    val quickIn: SpringSpec<Float> = spring(dampingRatio = 0.9f, stiffness = 700f)
    val quickOut: SpringSpec<Float> = spring(dampingRatio = 1f, stiffness = 700f)
    /** Меню програм: після дотику без відскоку, після змаху з розгоном. */
    val sheet: SpringSpec<Float> = spring(dampingRatio = 1f, stiffness = 300f)
    val fling: SpringSpec<Float> = spring(dampingRatio = 0.9f, stiffness = 300f)
    /** Перестановка значків, перехід планшет / стіл. */
    val layout: SpringSpec<Float> = spring(dampingRatio = 1f, stiffness = 250f)
    /** Прозорість і колір: без відскоку. */
    val fade: SpringSpec<Float> = spring(dampingRatio = 1f, stiffness = 1600f)
}
