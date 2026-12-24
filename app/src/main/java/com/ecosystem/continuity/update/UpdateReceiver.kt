package com.ecosystem.continuity.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import com.ecosystem.continuity.pc.PcBridge
import java.io.File

/** Відповіді Android про встановлення, а після оновлення чи перезавантаження — повернення зв'язку з комп'ютером. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED || intent.action == Intent.ACTION_BOOT_COMPLETED) {
            if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) File(context.cacheDir, "update.apk").delete()
            try {
                PcBridge.resume(context)
            } catch (e: IllegalStateException) {
                Log.w("UpdateReceiver", "Cannot reconnect in background", e)
            }
            return
        }
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                AppUpdate.status.value = "Підтвердіть оновлення"
                confirm?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> AppUpdate.status.value = ""
            PackageInstaller.STATUS_FAILURE_ABORTED -> AppUpdate.status.value = "Оновлення скасовано"
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                AppUpdate.status.value = "Нова версія не стає поверх цієї. Встановіть її вручну з Google Диска"
            else -> AppUpdate.status.value = "Не вдалося встановити. Спробуйте ще раз"
        }
    }
}
