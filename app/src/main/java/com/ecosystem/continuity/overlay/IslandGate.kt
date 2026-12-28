package com.ecosystem.continuity.overlay

/** Коли йде годинник очікування, острівець ховається, а котик не рухається (економимо батарею). */
object IslandGate {
    @Volatile
    var dreaming = false
        set(v) {
            field = v
            listener?.invoke()
        }

    var listener: (() -> Unit)? = null
}
