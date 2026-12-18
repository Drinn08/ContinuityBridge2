package com.ecosystem.continuity.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.ecosystem.continuity.core.ConnectionForegroundService

/** Дозволи, потрібні Nearby Connections на цій версії Android. */
fun requiredPermissions(): Array<String> = buildList {
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_ADVERTISE)
        add(Manifest.permission.BLUETOOTH_CONNECT)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.NEARBY_WIFI_DEVICES)
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}.toTypedArray()

fun Context.startBridge() {
    startForegroundService(Intent(this, ConnectionForegroundService::class.java))
}

@SuppressLint("BatteryLife")
fun Context.requestIgnoreBatteryOptimizations() {
    val powerManager = getSystemService(PowerManager::class.java)
    if (powerManager.isIgnoringBatteryOptimizations(packageName)) return
    startActivity(
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
    )
}

fun Context.openNotificationAccessSettings() {
    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
}

fun Context.clipboardText(): String =
    getSystemService(ClipboardManager::class.java)
        .primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
