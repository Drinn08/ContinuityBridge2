package com.ecosystem.continuity.core

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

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
