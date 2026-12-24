package com.ecosystem.continuity.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.ecosystem.continuity.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Опис найновішої версії: файл update.json, який збірка кладе поруч з APK. */
@Serializable
data class UpdateInfo(val versionCode: Int, val versionName: String, val sha256: String) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Назва версії потрапляє в адресу, тому приймаємо лише цифри й крапки. */
        fun parse(text: String): UpdateInfo {
            val info = try {
                json.decodeFromString<UpdateInfo>(text)
            } catch (e: SerializationException) {
                throw IOException("Bad update info", e)
            }
            if (!info.versionName.matches(Regex("[0-9]+(\\.[0-9]+)*"))) throw IOException("Bad version name")
            return info
        }
    }
}

/**
 * Оновлення застосунку з GitHub Releases. Завантажений файл ставиться, лише якщо збіглася
 * контрольна сума і він підписаний тим самим ключем, що й встановлений застосунок.
 */
object AppUpdate {
    private const val TAG = "AppUpdate"
    private const val RELEASES = "https://github.com/Drinn08/ContinuityBridge2/releases"
    private const val TIMEOUT_MS = 20_000

    /** Нова версія, якщо вона є. */
    val available = MutableStateFlow<UpdateInfo?>(null)

    /** Що відбувається зараз; порожньо, якщо нічого. */
    val status = MutableStateFlow("")
    val busy = MutableStateFlow(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** @return нова версія або null. Помилка мережі дає IOException. */
    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        val connection = open("$RELEASES/latest/download/update.json")
        val info = try {
            // Ще жодного випуску
            if (connection.responseCode == HttpURLConnection.HTTP_NOT_FOUND) return@withContext null
            UpdateInfo.parse(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
        info.takeIf { it.versionCode > BuildConfig.VERSION_CODE }.also { available.value = it }
    }

    /** Перевірка кнопкою або під час відкриття. @param quiet мовчати, якщо нового немає */
    fun checkNow(quiet: Boolean) = run {
        if (!quiet) status.value = "Перевіряю..."
        val found = try {
            check()
        } catch (e: IOException) {
            if (!quiet) status.value = "Не вдалося перевірити. Чи є інтернет?"
            return@run
        }
        if (!quiet) status.value = if (found == null) "У вас найновіша версія" else ""
    }

    fun install(context: Context) {
        val app = context.applicationContext
        if (!app.packageManager.canRequestPackageInstalls()) {
            status.value = "Дозвольте встановлення і натисніть «Оновити» ще раз"
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        run {
            try {
                val info = available.value ?: check() ?: return@run
                val file = withContext(Dispatchers.IO) { download(app, info).also { verify(app, it) } }
                status.value = "Встановлюю..."
                withContext(Dispatchers.IO) { startInstall(app, file) }
            } catch (e: WrongSignatureException) {
                status.value = "Нова версія підписана іншим ключем. Встановіть її вручну з Google Диска"
            } catch (e: IOException) {
                Log.w(TAG, "Update failed", e)
                status.value = "Не вдалося оновити. Спробуйте ще раз"
            } catch (e: IllegalStateException) {
                // Відповідь встановлювача Android: забагато сесій або сесію закрито
                Log.w(TAG, "Installer refused", e)
                status.value = "Android не прийняв оновлення. Спробуйте ще раз"
            } catch (e: SecurityException) {
                Log.w(TAG, "Installer refused", e)
                status.value = "Android заборонив встановлення. Перевірте дозвіл"
            }
        }
    }

    private fun run(action: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        scope.launch {
            try {
                action()
            } finally {
                busy.value = false
            }
        }
    }

    private fun open(address: String) = (URL(address).openConnection() as HttpURLConnection).apply {
        connectTimeout = TIMEOUT_MS
        readTimeout = TIMEOUT_MS
        useCaches = false
    }

    private fun download(context: Context, info: UpdateInfo): File {
        val file = File(context.cacheDir, "update.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        val connection = open("$RELEASES/download/v${info.versionName}/ContinuityBridge.apk")
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${connection.responseCode}")
            val total = connection.contentLengthLong
            var received = 0L
            connection.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        received += count
                        if (total > 0) status.value = "Завантажую: ${received * 100 / total}%"
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actual.equals(info.sha256, ignoreCase = true)) throw IOException("Wrong checksum")
        return file
    }

    private class WrongSignatureException : IOException("Wrong signature")

    private fun verify(context: Context, file: File) {
        val manager = context.packageManager
        val fresh = manager.getPackageArchiveInfo(file.path, signatureFlags) ?: throw IOException("Not an APK")
        if (fresh.packageName != context.packageName) throw IOException("Another application")
        val own = certificates(manager.getPackageInfo(context.packageName, signatureFlags))
        if (own.isEmpty() || certificates(fresh) != own) throw WrongSignatureException()
    }

    // Старий прапорець потрібен запасним: для файлів деякі версії Android не заповнюють signingInfo
    @Suppress("DEPRECATION")
    private val signatureFlags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun certificates(info: PackageInfo): Set<String> =
        (info.signingInfo?.apkContentsSigners ?: info.signatures ?: emptyArray())
            .map { it.toCharsString() }.toSet()

    private fun startInstall(context: Context, file: File) {
        val installer = context.packageManager.packageInstaller
        val parameters = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        parameters.setAppPackageName(context.packageName)
        // Перше оновлення Android попросить підтвердити, наступні може поставити сам
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            parameters.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(parameters)
        installer.openSession(id).use { session ->
            session.openWrite("update", 0, file.length()).use { output ->
                file.inputStream().use { it.copyTo(output) }
                session.fsync(output)
            }
            // Android дописує в цей намір результат, тому він має бути змінним
            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val result = PendingIntent.getBroadcast(
                context, id, Intent(context, UpdateReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or mutable
            )
            session.commit(result.intentSender)
        }
    }
}
