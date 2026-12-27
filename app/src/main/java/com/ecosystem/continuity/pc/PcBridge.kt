package com.ecosystem.continuity.pc

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/** Код, який має збігатися з кодом на екрані комп'ютера. */
data class PcPairingRequest(val code: String)

/** Чому немає зв'язку. Головна показує причину і кнопку, яка її виправляє. */
enum class PcProblem { NO_NETWORK, TAILSCALE_OFF, NOT_FOUND, NOT_PAIRED }

/** Спільна точка доступу до з'єднання з комп'ютером: екран читає стан і надсилає команди. */
object PcBridge {
    const val STATUS_OFF = "Відключено"

    val status = MutableStateFlow(STATUS_OFF)
    val isRunning = MutableStateFlow(false)
    val isReady = MutableStateFlow(false)
    /** Стан іншого пристрою (телефона), який пересилає ПК: назва, заряд, чи заряджається. */
    val phone = MutableStateFlow<Triple<String, Int, Boolean>?>(null)
    /** Останні сповіщення телефона (назва, текст), що прийшли напряму з телефона. */
    val phoneNotes = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val pcName = MutableStateFlow<String?>(null)
    val transfer = MutableStateFlow("")

    /** Яким шляхом з'єдналися: домашня мережа чи Tailscale. */
    val route = MutableStateFlow("")
    val pairingRequest = MutableStateFlow<PcPairingRequest?>(null)

    /** Дістає токен Google з потрібним nonce; ставить вікно застосунку, бо вхід показує системне вікно. */
    @Volatile var googleToken: (suspend (String) -> String?)? = null

    val problem = MutableStateFlow<PcProblem?>(null)

    /** Іде завантаження з екрана «Файли ПК». */
    val downloading = MutableStateFlow(false)

    /** Росте з кожним файлом, який зберіг комп'ютер: екран оновлює перелік. */
    val sentFiles = MutableStateFlow(0)

    /** Посилання на спільну папку Google Диска або "". */
    val sharedFolder = MutableStateFlow("")

    /** Острівець просить показати «Файли ПК». */
    val openFiles = MutableStateFlow(false)

    private val scope = MainScope()
    private var download: Job? = null
    private var connection: PcConnection? = null

    fun loadSaved(context: Context) {
        val saved = PcStore(context).load()
        pcName.value = saved?.name
        sharedFolder.value = saved?.sharedFolder.orEmpty()
    }

    fun connect(context: Context) {
        context.startForegroundService(Intent(context, PcBridgeService::class.java))
    }

    fun pair(context: Context, address: String) {
        context.startForegroundService(
            Intent(context, PcBridgeService::class.java)
                .putExtra(PcBridgeService.EXTRA_PAIR_ADDRESS, address.trim())
        )
    }

    /** Чи хоче користувач бути на зв'язку: після оновлення застосунку з'єднання відновлюється саме. */
    internal fun remember(context: Context, connected: Boolean) {
        context.getSharedPreferences("pc", Context.MODE_PRIVATE).edit().putBoolean("connected", connected).apply()
    }

    fun resume(context: Context) {
        if (context.getSharedPreferences("pc", Context.MODE_PRIVATE).getBoolean("connected", false)) connect(context)
    }

    fun disconnect(context: Context) {
        remember(context, false)
        context.stopService(Intent(context, PcBridgeService::class.java))
    }

    fun forget(context: Context) {
        disconnect(context)
        PcStore(context).clear()
        PeerLink.clear(context)   // після PcStore: пізній PEER_INFO побачить, що ПК уже забуто
        pcName.value = null
        sharedFolder.value = ""
    }

    fun answerPairing(accepted: Boolean) { connection?.answerPairing(accepted) }
    fun sendClipboard(text: String) { connection?.sendClipboard(text) }
    fun sendUrl(url: String) { connection?.sendUrl(url) }

    /** @param folder папка комп'ютера або "", щоб він поклав у свої завантаження */
    fun sendFiles(uris: List<Uri>, folder: String = "") { connection?.sendFiles(uris, folder) }
    fun sendClipImage(uri: Uri) { connection?.sendClipImage(uri) }

    suspend fun listPc(path: String): List<PcFileEntry> =
        (connection ?: throw PcFileException(PcFileError.FAILED)).list(path)

    /** Завантажує файл комп'ютера. Живе довше за екран, тому поворот телефону його не зупиняє. */
    fun download(context: Context, path: String, open: Boolean) {
        val connection = connection ?: return
        if (downloading.value) {
            transfer.value = "Спершу дочекайтеся попереднього файлу"
            return
        }
        val app = context.applicationContext
        downloading.value = true
        download = scope.launch {
            try {
                val uri = connection.fetch(path, toCache = open)
                if (open) openFile(app, uri, path.substringAfterLast('/'))
            } catch (e: CancellationException) {
                transfer.value = "Скасовано"
                throw e
            } catch (e: IOException) {
                transfer.value = "Не вдалося завантажити"
            } finally {
                downloading.value = false
            }
        }
    }

    /** Спробувати зараз, не чекаючи паузи. */
    fun retry() { connection?.retryNow() }

    fun cancelDownload() { download?.cancel() }

    private fun openFile(context: Context, uri: Uri, name: String) {
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeType(name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        transfer.value = try {
            context.startActivity(view)
            ""
        } catch (e: ActivityNotFoundException) {
            "Немає застосунку, який відкриває такі файли. Натисніть «Завантажити»"
        }
    }

    internal fun audioChannel(): PcChannel? = connection?.audioChannel()

    fun lockPc() { connection?.lockPc() }
    fun tabletInput() { connection?.tabletInput() }
    fun setScale(percent: Int) { connection?.setScale(percent) }
    fun sendNotification(title: String, text: String, key: String = "") {
        connection?.sendNotification(title, text, key)
        PeerLink.sendNotification(title, text)
    }
    fun sendCall(state: String, caller: String) { connection?.sendCall(state, caller) }

    private var onAppOpened: (() -> Unit)? = null
    fun appOpened() { onAppOpened?.invoke() }

    internal fun attach(newConnection: PcConnection, appOpened: () -> Unit) {
        connection = newConnection
        onAppOpened = appOpened
        isRunning.value = true
    }

    internal fun detach() {
        connection = null
        onAppOpened = null
        isRunning.value = false
        isReady.value = false
        pairingRequest.value = null
        problem.value = null
        status.value = STATUS_OFF
    }
}
