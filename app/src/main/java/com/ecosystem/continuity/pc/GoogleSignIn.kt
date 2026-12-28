package com.ecosystem.continuity.pc

import android.app.Activity
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import org.json.JSONObject
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

/**
 * Вхід через Google. Ідентифікатори клієнтів - не секрети (їх бачить кожен застосунок),
 * секрет комп'ютера лишається лише на комп'ютері.
 */
object GoogleSignIn {
    const val WEB_ID = "694206866708-5rep4br10jm911n60ggg7vf8pr35kn6q.apps.googleusercontent.com"
    const val DESKTOP_ID = "694206866708-6f3dvuj9cfaee7cfulpv9t38n9ujllu0.apps.googleusercontent.com"

    /** Токен Google з потрібним nonce; null, якщо користувач відмовився або входу немає. Потрібне вікно застосунку. */
    suspend fun token(activity: Activity, nonce: String): String? {
        val option = GetGoogleIdOption.Builder()
            .setServerClientId(WEB_ID)
            .setFilterByAuthorizedAccounts(false)
            .setNonce(nonce)
            .build()
        return try {
            val result = CredentialManager.create(activity)
                .getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(option).build())
            val credential = result.credential
            if (credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
                GoogleIdTokenCredential.createFrom(credential.data).idToken
            else null
        } catch (e: GetCredentialException) {
            null
        }
    }

    /** Токен без вікна: працює, лише якщо акаунт уже дозволено. Інакше null. */
    suspend fun silentToken(context: android.content.Context): String? {
        val option = GetGoogleIdOption.Builder()
            .setServerClientId(WEB_ID)
            .setFilterByAuthorizedAccounts(true)
            .setAutoSelectEnabled(true)
            .build()
        return try {
            val result = CredentialManager.create(context)
                .getCredential(context, GetCredentialRequest.Builder().addCredentialOption(option).build())
            val credential = result.credential
            if (credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
                GoogleIdTokenCredential.createFrom(credential.data).idToken
            else null
        } catch (e: Exception) {
            null
        }
    }

    /** Спільне число обох сторін: прив'язує токени до сертифіката комп'ютера й до цього сполучення. */
    fun pairNonce(certificateHash: ByteArray, phoneNonce: ByteArray, pcNonce: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(
            PcPairing.hash("CB-pair-v2".toByteArray(), certificateHash, phoneNonce, pcNonce)
        )

    /** sub із токена без перевірки: лише для токена, який щойно видав нам сам Google. */
    fun subOf(jwt: String): String? = runCatching { payload(jwt).getString("sub") }.getOrNull()

    /** Блокує потік. Повертає sub, якщо підпис Google, видавець, аудиторія, час і nonce правильні. */
    fun verify(jwt: String, audience: String, nonce: String): String? = runCatching {
        val parts = jwt.split('.')
        if (parts.size != 3) return null
        val header = JSONObject(String(decode(parts[0])))
        if (header.getString("alg") != "RS256") return null
        val key = findKey(header.getString("kid")) ?: return null
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initVerify(key)
            update((parts[0] + "." + parts[1]).toByteArray())
        }
        if (!signature.verify(decode(parts[2]))) return null
        val claims = payload(jwt)
        val issuer = claims.getString("iss")
        if (issuer != "https://accounts.google.com" && issuer != "accounts.google.com") return null
        if (claims.getString("aud") != audience) return null
        if (claims.getLong("exp") < System.currentTimeMillis() / 1000 - 300) return null
        if (claims.optString("nonce") != nonce) return null
        claims.getString("sub").takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun payload(jwt: String) = JSONObject(String(decode(jwt.split('.')[1])))
    private fun decode(text: String): ByteArray = Base64.getUrlDecoder().decode(text)

    private fun findKey(kid: String): java.security.PublicKey? {
        val connection = URL("https://www.googleapis.com/oauth2/v3/certs").openConnection() as HttpURLConnection
        connection.connectTimeout = 8000
        connection.readTimeout = 8000
        return try {
            val keys = JSONObject(connection.inputStream.bufferedReader().readText()).getJSONArray("keys")
            (0 until keys.length()).map { keys.getJSONObject(it) }.firstOrNull { it.getString("kid") == kid }?.let {
                KeyFactory.getInstance("RSA").generatePublic(
                    RSAPublicKeySpec(BigInteger(1, decode(it.getString("n"))), BigInteger(1, decode(it.getString("e"))))
                )
            }
        } finally {
            connection.disconnect()
        }
    }
}
