package com.ecosystem.continuity.launcher

import android.content.Context
import android.provider.Settings

/** На Samsung у режимі DeX знизу є своя панель завдань: поки CatPix малює власну, чужу ховаємо, а вийшовши з лаунчера повертаємо. */
internal object SamsungBar {
    private const val KEY = "task_bar"

    fun hide(context: Context) {
        runCatching {
            val p = context.getSharedPreferences("catpix_samsung_bar", Context.MODE_PRIVATE)
            val cur = Settings.Global.getInt(context.contentResolver, KEY, -1)
            if (cur < 0) return
            if (cur == 1) p.edit().putInt("prev", 1).apply()
            if (cur != 0) Settings.Global.putInt(context.contentResolver, KEY, 0)
        }
    }

    fun restore(context: Context) {
        runCatching {
            val p = context.getSharedPreferences("catpix_samsung_bar", Context.MODE_PRIVATE)
            val prev = p.getInt("prev", -1)
            if (prev == 1 && Settings.Global.getInt(context.contentResolver, KEY, -1) == 0) Settings.Global.putInt(context.contentResolver, KEY, 1)
            p.edit().remove("prev").apply()
        }
    }
}
