package com.ecosystem.continuity.core

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@Serializable
data class TrustedDevice(val id: String, val name: String, val key: String)

@Serializable
private data class TrustState(
    val localId: String,
    val devices: List<TrustedDevice> = emptyList()
)

/**
 * Ідентифікатор цього пристрою та ключі довірених пристроїв.
 * Файл лежить у noBackupFilesDir, щоб ключі не потрапляли в резервні копії.
 */
class TrustStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "trusted_devices.json"))
    private var state = load()

    val localId: String get() = state.localId
    val isEmpty: Boolean get() = state.devices.isEmpty()

    fun find(id: String): TrustedDevice? = state.devices.find { it.id == id }

    fun add(device: TrustedDevice) =
        save(state.copy(devices = state.devices.filter { it.id != device.id } + device))

    fun clear() = save(state.copy(devices = emptyList()))

    private fun load(): TrustState =
        runCatching {
            Json.decodeFromString<TrustState>(String(file.readFully(), Charsets.UTF_8))
        }.getOrElse {
            val id = PairingCrypto.random(8).joinToString("") { b -> "%02x".format(b) }
            TrustState(localId = id).also(::write)
        }

    private fun save(newState: TrustState) {
        write(newState)
        state = newState
    }

    private fun write(newState: TrustState) {
        val stream = file.startWrite()
        try {
            stream.write(Json.encodeToString(newState).toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }
}

object PairingCrypto {
    private val secureRandom = SecureRandom()

    fun random(size: Int): ByteArray = ByteArray(size).also(secureRandom::nextBytes)

    fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun decode(text: String): ByteArray = Base64.getDecoder().decode(text)

    /** Спільний ключ з випадкових частин обох пристроїв; порядок частин не має значення. */
    fun sharedKey(a: ByteArray, b: ByteArray): ByteArray {
        val (first, second) = listOf(encode(a), encode(b)).sorted()
        return MessageDigest.getInstance("SHA-256").digest("$first|$second".toByteArray())
    }

    /**
     * Доказ володіння ключем. Прив'язаний до токена конкретного з'єднання, тому його
     * не можна повторити в іншому з'єднанні, і до відправника, тому не можна відбити назад.
     */
    fun proof(key: ByteArray, connectionToken: ByteArray, senderId: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        mac.update(connectionToken)
        return mac.doFinal(senderId.toByteArray())
    }
}
