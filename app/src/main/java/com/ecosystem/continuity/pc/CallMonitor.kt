package com.ecosystem.continuity.pc

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.provider.ContactsContract.PhoneLookup
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat

/** Стани дзвінка в протоколі. Мають збігатися з CallState у програмі для Windows. */
object PcCallState {
    const val RINGING = "RINGING"
    const val ACTIVE = "ACTIVE"
    const val ENDED = "ENDED"
}

/** Стежить за вхідними дзвінками та виконує команди з комп'ютера. */
class CallMonitor(
    private val context: Context,
    private val onChange: (state: String, caller: String) -> Unit
) {
    companion object {
        private const val TAG = "CallMonitor"

        val PERMISSIONS = arrayOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.ANSWER_PHONE_CALLS
        )

        fun hasPermissions(context: Context): Boolean = PERMISSIONS.all { isGranted(context, it) }

        private fun isGranted(context: Context, permission: String) =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    private val telecom = context.getSystemService(TelecomManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)

    @Volatile private var state = PcCallState.ENDED
    @Volatile private var caller = ""
    private var ringerModeToRestore: Int? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
            when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
                TelephonyManager.EXTRA_STATE_RINGING -> {
                    // Система повідомляє двічі: спершу без номера, потім з ним
                    @Suppress("DEPRECATION")
                    val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
                    if (!number.isNullOrEmpty()) caller = contactName(number) ?: number
                    update(PcCallState.RINGING)
                }
                // Вихідні дзвінки на комп'ютері не показуємо
                TelephonyManager.EXTRA_STATE_OFFHOOK ->
                    if (state == PcCallState.RINGING) update(PcCallState.ACTIVE)
                TelephonyManager.EXTRA_STATE_IDLE -> {
                    restoreRinger()
                    if (state != PcCallState.ENDED) update(PcCallState.ENDED)
                    caller = ""
                }
            }
        }
    }

    fun start() {
        // Подію надсилає сама система; підробити її інші програми не можуть
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    fun stop() {
        context.unregisterReceiver(receiver)
        restoreRinger()
    }

    /** Комп'ютер підключився посеред дзвінка: повідомляємо про нього. */
    fun resend() {
        if (state != PcCallState.ENDED) onChange(state, caller)
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun answer() = guarded { telecom.acceptRingingCall() }

    /** Відхиляє вхідний дзвінок або завершує розмову, що почалася з нього. */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun hangUp() = guarded { if (state != PcCallState.ENDED) telecom.endCall() }

    /** Вимикає звук до кінця цього дзвінка, лишаючи вібрацію. */
    @Synchronized
    fun silence() = guarded {
        if (state == PcCallState.RINGING && audio.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
            audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
            ringerModeToRestore = AudioManager.RINGER_MODE_NORMAL
        }
    }

    @Synchronized
    private fun restoreRinger() = guarded {
        ringerModeToRestore?.let { audio.ringerMode = it }
        ringerModeToRestore = null
    }

    private fun guarded(action: () -> Unit) {
        try {
            action()
        } catch (e: SecurityException) {
            Log.w(TAG, "Call command is not permitted", e)
            PcBridge.transfer.value = "Немає дозволу керувати дзвінками"
        }
    }

    private fun update(newState: String) {
        state = newState
        onChange(newState, caller)
    }

    private fun contactName(number: String): String? {
        if (!isGranted(context, Manifest.permission.READ_CONTACTS)) return null
        return runCatching {
            context.contentResolver.query(
                Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)),
                arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null
            )?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
    }
}
