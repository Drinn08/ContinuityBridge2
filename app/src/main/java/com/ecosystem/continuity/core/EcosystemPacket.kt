package com.ecosystem.continuity.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object PacketType {
    const val PING = "PING"
    const val CLIPBOARD = "CLIPBOARD"
    const val NOTIFICATION = "NOTIFICATION"

    // Службові, лише для перевірки пристрою
    const val PAIR = "PAIR"
    const val AUTH = "AUTH"
}

@Serializable
data class EcosystemPacket(
    val type: String,
    val senderDevice: String,
    val title: String = "",
    val body: String = ""
) {
    fun toBytes(): ByteArray = json.encodeToString(this).toByteArray(Charsets.UTF_8)

    companion object {
        // Нові поля в майбутніх версіях не зламають старі
        private val json = Json { ignoreUnknownKeys = true }

        fun fromBytes(bytes: ByteArray): EcosystemPacket =
            json.decodeFromString(String(bytes, Charsets.UTF_8))
    }
}
