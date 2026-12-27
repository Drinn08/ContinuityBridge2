package com.ecosystem.continuity.ui

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import com.ecosystem.continuity.BuildConfig
import com.ecosystem.continuity.R
import com.ecosystem.continuity.pc.CallMonitor
import com.ecosystem.continuity.pc.PcBridge
import com.ecosystem.continuity.pc.PcTileService
import com.ecosystem.continuity.pc.PhoneStorage
import com.ecosystem.continuity.update.AppUpdate

/** Дозволи для зв'язку з комп'ютером. Без кожного з них не працює лише своя частина. */
enum class PcPermission(val title: String, val text: String, val short: String) {
    NOTIFICATIONS("Сповіщення", "Показувати сповіщення телефону на комп'ютері", "сповіщення"),
    CALLS("Дзвінки", "Показувати, хто дзвонить, і відповідати з комп'ютера", "дзвінки"),
    FILES("Усі файли", "Відкривати файли телефону на комп'ютері. Бачить їх лише доданий комп'ютер", "файли телефону"),
    BACKGROUND("Робота у фоні", "Щоб Android не розривав зв'язок для економії батареї", "роботу у фоні");

    fun isGranted(context: Context): Boolean = when (this) {
        NOTIFICATIONS -> context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
        CALLS -> CallMonitor.hasPermissions(context)
        // До Android 11 такого дозволу немає, і просити його марно
        FILES -> Build.VERSION.SDK_INT < Build.VERSION_CODES.R || PhoneStorage.isAllowed()
        BACKGROUND -> context.getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(context.packageName)
    }

    companion object {
        /** Фон теж показуємо: без нього Samsung присипляє зв'язок, і сповіщення губляться. */
        fun missing(context: Context): List<PcPermission> =
            entries.filter { !it.isGranted(context) }
    }
}

@Composable
fun SettingsScreen(onBack: () -> Unit, onPhones: () -> Unit) {
    val context = LocalContext.current
    val pcName by PcBridge.pcName.collectAsState()
    var forgetting by remember { mutableStateOf(false) }

    if (forgetting) {
        AlertDialog(
            onDismissRequest = { forgetting = false },
            title = { Text("Забути ${pcName ?: "комп'ютер"}?") },
            text = { Text("Щоб підключитися знову, доведеться ще раз звірити код.") },
            confirmButton = {
                Button(onClick = {
                    PcBridge.forget(context)
                    forgetting = false
                }) { Text("Забути") }
            },
            dismissButton = { TextButton(onClick = { forgetting = false }) { Text("Скасувати") } }
        )
    }

    Page(title = "Налаштування", onBack = onBack) {
        PermissionsGroup()
        SettingsGroup("Комп'ютер") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                SettingsRow("Кнопка в шторці", "Підключати комп'ютер одним дотиком") { addTile(context) }
            }
            SettingsRow(
                "Забути комп'ютер", pcName ?: "Ще не додано", enabled = pcName != null
            ) { forgetting = true }
        }
        SettingsGroup("Острівець") {
            val on = remember { mutableStateOf(com.ecosystem.continuity.overlay.TabletOverlay.enabled(context)) }
            SettingsRow(
                "Острівець зверху екрана",
                if (on.value) "Увімкнено: сповіщення, дзвінки й керування ПК" else "Вимкнено"
            ) {
                on.value = !on.value
                com.ecosystem.continuity.overlay.TabletOverlay.setEnabled(context, on.value)
            }
        }
        SettingsGroup("Звук") {
            val playing by com.ecosystem.continuity.pc.AudioToPc.active.collectAsState()
            val problem by com.ecosystem.continuity.pc.AudioToPc.problem.collectAsState()
            val ready by PcBridge.isReady.collectAsState()
            val capture = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
                val data = r.data
                if (r.resultCode == android.app.Activity.RESULT_OK && data != null) {
                    com.ecosystem.continuity.pc.AudioToPc.start(context, r.resultCode, data)
                }
            }
            val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
                if (ok) capture.launch(com.ecosystem.continuity.pc.AudioToPc.projectionIntent(context))
            }
            SettingsRow(
                "Звук планшета на комп'ютері",
                when {
                    playing -> "Увімкнено: звук грає на ПК. Дотик вимикає"
                    problem.isNotEmpty() -> problem
                    !ready -> "Спершу підключіть комп'ютер"
                    else -> "Вимкнено. Деякі програми забороняють захоплення звуку"
                },
                enabled = playing || ready
            ) {
                if (playing) com.ecosystem.continuity.pc.AudioToPc.stop(context)
                else if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                ) capture.launch(com.ecosystem.continuity.pc.AudioToPc.projectionIntent(context))
                else mic.launch(android.Manifest.permission.RECORD_AUDIO)
            }
        }
        SettingsGroup("Режим очікування") {
            SettingsRow("Годинник на планшеті", "Вмикається, коли планшет 3 хвилини без діла. Вибір заставки") {
                runCatching { context.startActivity(Intent(Settings.ACTION_DREAM_SETTINGS)) }
            }
        }
        SettingsGroup("Інші пристрої") {
            SettingsRow("Інший телефон або планшет", "Сповіщення й буфер між двома Android", onClick = onPhones)
        }
        UpdateGroup()
    }
}

@Composable
private fun PermissionsGroup() {
    val context = LocalContext.current
    val granted by rememberOnResume { c -> PcPermission.entries.associateWith { it.isGranted(c) } }
    val calls = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // Після двох відмов Android більше не питає: лишаються тільки налаштування застосунку
        if (!CallMonitor.hasPermissions(context)) {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            )
        }
    }

    SettingsGroup("Дозволи") {
        PcPermission.entries.forEach { permission ->
            SettingsRow(
                title = permission.title,
                text = permission.text,
                trailing = {
                    if (granted[permission] == true) {
                        Icon(
                            Icons.Filled.Check, contentDescription = "Надано",
                            tint = Tint.Green
                        )
                    } else {
                        Text("Надати", color = MaterialTheme.colorScheme.primary)
                    }
                }
            ) {
                when (permission) {
                    PcPermission.NOTIFICATIONS -> context.openNotificationAccessSettings()
                    PcPermission.CALLS -> if (granted[permission] != true) calls.launch(CallMonitor.PERMISSIONS)
                    PcPermission.FILES -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    }
                    PcPermission.BACKGROUND -> context.requestIgnoreBatteryOptimizations()
                }
            }
        }
    }
}

@Composable
private fun UpdateGroup() {
    val context = LocalContext.current
    val update by AppUpdate.available.collectAsState()
    val status by AppUpdate.status.collectAsState()
    val busy by AppUpdate.busy.collectAsState()

    SettingsGroup("Застосунок") {
        val info = update
        if (info != null) {
            SettingsRow("Оновити до версії ${info.versionName}", status, enabled = !busy) { AppUpdate.install(context) }
        } else {
            SettingsRow("Перевірити оновлення", status.ifEmpty { "Версія ${BuildConfig.VERSION_NAME}" }, enabled = !busy) {
                AppUpdate.checkNow(quiet = false)
            }
        }
    }
}

private fun addTile(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    context.getSystemService(StatusBarManager::class.java).requestAddTileService(
        ComponentName(context, PcTileService::class.java),
        "Комп'ютер",
        android.graphics.drawable.Icon.createWithResource(context, R.drawable.ic_link),
        context.mainExecutor
    ) { }
}
