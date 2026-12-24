package com.ecosystem.continuity.overlay

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow

/**
 * Пружина, як у острівця на ПК (Motion/Spring.cs): значення тягнеться до цілі, трохи перелітає й заспокоюється.
 * Ціль можна змінити посеред руху, швидкість збережеться.
 */
class IslandSpring(start: Double) {
    var value = start
        private set
    var target = start
        private set
    private var speed = 0.0
    private var stiffness = 200.0
    private var friction = 25.0

    /** time: скільки приблизно триває рух; bounce: 0 = без відскоку, 1 = гойдається вічно */
    fun to(goal: Double, time: Double, bounce: Double) {
        target = goal
        stiffness = (2 * PI / time).pow(2)
        friction = 4 * PI * (1 - bounce) / time
    }

    fun jump(v: Double) {
        value = v
        target = v
        speed = 0.0
    }

    val still get() = abs(target - value) < 0.002 && abs(speed) < 0.02

    fun step(seconds: Double) {
        val h = 1.0 / 240
        var left = min(seconds, 0.1)
        while (left > 0) {
            val dt = min(left, h)
            speed += (stiffness * (target - value) - friction * speed) * dt
            value += speed * dt
            left -= h
        }
        if (still) jump(target)
    }
}
