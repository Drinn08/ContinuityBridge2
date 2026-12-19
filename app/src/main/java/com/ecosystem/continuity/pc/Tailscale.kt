package com.ecosystem.continuity.pc

import android.content.Context
import android.content.Intent
import java.net.NetworkInterface

/** Вмикання Tailscale: без нього комп'ютер недосяжний поза домом. */
object Tailscale {
    private const val PACKAGE = "com.tailscale.ipn"
    private const val ACTION_CONNECT = "com.tailscale.ipn.CONNECT_VPN"

    /** Адреси Tailscale: 100.64.0.0 – 100.127.255.255. */
    fun isAddress(address: String): Boolean {
        val parts = address.split('.').map { it.toIntOrNull() ?: return false }
        return parts.size == 4 && parts[0] == 100 && parts[1] in 64..127
    }

    /** Мобільний оператор теж може видавати такі адреси, тому дивимося лише на VPN. */
    fun isActive(): Boolean = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().any { network ->
            network.name.startsWith("tun") && network.isUp &&
                network.inetAddresses.toList().any { isAddress(it.hostAddress.orEmpty()) }
        }
    }.getOrDefault(false)

    /** null, якщо Tailscale не встановлено. */
    fun openIntent(context: Context): Intent? = context.packageManager.getLaunchIntentForPackage(PACKAGE)

    /** Просить Tailscale увімкнутися. Спрацює, якщо в ньому вже виконано вхід. */
    fun requestConnect(context: Context) {
        context.sendBroadcast(Intent(ACTION_CONNECT).setPackage(PACKAGE))
    }
}
