package com.ecosystem.continuity.overlay

/** Коли йде годинник очікування, острівець ховається, а котик не рухається (економимо батарею). */
object IslandGate {
    @Volatile
    var dreaming = false
        set(v) {
            field = v
            listener?.invoke()
        }

    /** CatPix зараз на екрані: там котик живе на картці ПК, тож котик острівця ховається (кіт лише один) */
    @Volatile
    var launcherFront = false
        set(v) {
            field = v
            listener?.invoke()
        }

    var listener: (() -> Unit)? = null
}
