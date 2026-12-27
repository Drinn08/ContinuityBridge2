package com.ecosystem.continuity.pc

import com.ecosystem.continuity.CrashLog
import com.ecosystem.continuity.services.NotificationBridge
import android.content.ClipData
import android.content.Intent
import android.content.ClipboardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.util.Log
import com.ecosystem.continuity.core.PairingCrypto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

/**
 * З'єднання з програмою на комп'ютері через домашню мережу або Tailscale.
 * Перший раз комп'ютер підтверджується кодом, далі телефон підключається сам.
 */
class PcConnection(
    private val context: Context,
    private val onNotice: (String) -> Unit,
    /** Комп'ютер підключився й готовий приймати повідомлення. */
    private val onReady: () -> Unit,
    /** Команда щодо дзвінка: один із типів PcMessageType.CALL_*. */
    private val onCallCommand: (String) -> Unit
) {
    private companion object {
        const val TAG = "PcConnection"
        const val PING_MS = 20_000L
        const val READ_TIMEOUT_MS = 60_000
        const val CONFIRM_TIMEOUT_MS = 110_000
        const val MIN_RETRY_MS = 2_000L
        const val MAX_RETRY_MS = 30_000L

        /** Комп'ютер давно вимкнено: бережемо батарею. Екран, мережа чи нове сповіщення будять пошук одразу. */
        const val LONG_RETRY_MS = 120_000L
        const val LONG_RETRY_AFTER = 20
        const val OPEN_TIMEOUT_MS = 40_000L

        /** Через посередника, хоча комп'ютер уже поруч: як часто пробуємо перейти на пряме з'єднання. */
        const val MIN_HOME_CHECK_MS = 20_000L
        const val MAX_HOME_CHECK_MS = 10 * 60_000L
        const val MAX_UNSENT = 30
        const val UNSENT_AGE_MS = 15 * 60_000L
        const val MAX_NOTIFICATION_LENGTH = 500
        const val MAX_ADDRESSES = 8
        const val ANSWER_TIMEOUT_MS = 25_000L
        const val SHARED_FOLDER_PREFIX = "https://drive.google.com/drive/folders/"
        const val DISCOVERY_MS = 3_000L

        /** Фора домашній мережі: вона швидша за Tailscale. */
        const val TAILSCALE_DELAY_MS = 800L
        const val TAILSCALE_START_MS = 10_000L

        /** Посередник вмикається, лише якщо ні дім, ні Tailscale не відповіли. */
        const val RELAY_DELAY_MS = 2_500L
    }

    /** Комп'ютер відповів, але не приймає цей телефон. */
    private class DeniedException : IOException("Denied")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Сповіщення й стани дзвінка мають дійти в тому ж порядку, у якому сталися. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val orderedDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val store = PcStore(context)
    private val sendFilesLock = Mutex()
    private val outgoing = ConcurrentHashMap<Int, String>()
    private val nextFileId = AtomicInteger()

    /** Файл, який ми попросили в комп'ютера. */
    private class Download(val toCache: Boolean) {
        val done = CompletableDeferred<Uri>()
    }

    private val storage = PhoneStorage(context)
    private val nextRequest = AtomicInteger()
    private val questions = ConcurrentHashMap<Int, CompletableDeferred<PcMessage>>()
    private val downloads = ConcurrentHashMap<Int, Download>()

    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Сповіщення, які прийшли, поки комп'ютер був не на зв'язку: віддаємо їх після з'єднання. */
    private val unsent = ArrayDeque<PcMessage>()

    private var job: Job? = null
    private var pairingAnswer: CompletableDeferred<Boolean>? = null
    @Volatile private var transport: PcTransport? = null
    @Volatile private var ready: PcChannel? = null

    // Команди

    fun start() {
        if (job?.isActive != true) restart { connectLoop() }
    }

    fun pair(address: String) = restart {
        if (addPc(address)) connectLoop()
    }

    /** Мережа змінилася: повторити спробу, не чекаючи паузи. */
    fun retryNow() {
        wake.trySend(Unit)
    }

    fun stop() {
        scope.cancel()
        transport?.close()
    }

    fun answerPairing(accepted: Boolean) {
        pairingAnswer?.complete(accepted)
    }

    /** Канал для потоку звуку, доки є зв'язок з ПК; null, якщо його немає. */
    fun audioChannel(): PcChannel? = ready

    fun lockPc() = send { it.write(PcMessage(PcMessageType.LOCK)) }

    fun tabletInput() = send { it.write(PcMessage(PcMessageType.TABLET_INPUT)) }
    fun setScale(percent: Int) = send { it.write(PcMessage(PcMessageType.SET_SCALE, size = percent.toLong())) }

    fun sendClipboard(text: String) = send {
        try {
            it.write(PcMessage(PcMessageType.CLIPBOARD, text = text))
            PcBridge.transfer.value = "Буфер надіслано"
        } catch (e: MessageTooLargeException) {
            PcBridge.transfer.value = "Завеликий текст для буфера"
        }
    }

    fun sendUrl(url: String) = send {
        it.write(PcMessage(PcMessageType.OPEN_URL, text = url))
        PcBridge.transfer.value = "Посилання надіслано"
    }

    fun sendNotification(title: String, text: String, key: String) {
        val message = PcMessage(
            PcMessageType.NOTIFICATION,
            name = title.take(MAX_NOTIFICATION_LENGTH), text = text.take(MAX_NOTIFICATION_LENGTH),
            key = key.take(MAX_NOTIFICATION_LENGTH), size = System.currentTimeMillis()
        )
        if (ready == null) {
            keepUnsent(message)
            retryNow()
        } else send(quiet = true) { deliver(it, message) }
    }

    private fun keepUnsent(message: PcMessage) = synchronized(unsent) {
        // Те саме сповіщення оновилося: досить останнього тексту
        if (message.key.isNotEmpty()) unsent.removeAll { it.key == message.key }
        unsent.addLast(message)
        while (unsent.size > MAX_UNSENT) unsent.removeFirst()
    }

    private fun deliver(channel: PcChannel, message: PcMessage) {
        try {
            channel.write(message)
        } catch (e: IOException) {
            keepUnsent(message)
            throw e
        }
    }

    /** Викликається після з'єднання: віддає те, що назбиралося, якщо воно ще не застаріло. */
    fun sendUnsent() = send(quiet = true) { channel ->
        val waiting = synchronized(unsent) { unsent.toList().also { unsent.clear() } }
        for ((index, message) in waiting.withIndex()) {
            if (System.currentTimeMillis() - message.size > UNSENT_AGE_MS) continue
            try {
                channel.write(message)
            } catch (e: IOException) {
                waiting.drop(index).forEach(::keepUnsent)
                throw e
            }
        }
    }

    fun sendCall(state: String, caller: String) = send(quiet = true) {
        it.write(PcMessage(PcMessageType.CALL, name = caller, text = state))
    }

    /** Надсилає збережені збої на ПК і стирає їх лише після успішного запису. */
    fun sendCrashes() {
        val text = CrashLog.pending(context) ?: return
        send(quiet = true) {
            it.write(PcMessage(PcMessageType.CRASH, text = text))
            CrashLog.clear(context)
        }
    }

    fun sendBattery(percent: Int, charging: Boolean) = send(quiet = true) {
        it.write(
            PcMessage(PcMessageType.BATTERY, text = if (charging) "CHARGING" else "", size = percent.toLong())
        )
    }

    fun sendFiles(uris: List<Uri>, folder: String = "") = send { channel ->
        sendFilesLock.withLock { uris.forEach { sendFile(channel, it, folder) } }
    }

    /** Картинка з буфера: ім'я з «clip-», щоб комп'ютер поклав її у свій буфер. */
    fun sendClipImage(uri: Uri) = send { channel ->
        sendFilesLock.withLock {
            val info = try { context.fileInfo(uri) } catch (e: RuntimeException) { OutgoingFileInfo("image.png", -1) }
            val input = try { context.contentResolver.openInputStream(uri) } catch (e: Exception) { null }
            if (input != null) sendStream(channel, OutgoingFileInfo("clip-" + info.name, info.size), input)
        }
    }

    // Файли комп'ютера

    suspend fun list(path: String): List<PcFileEntry> = withContext(Dispatchers.IO) {
        val all = mutableListOf<PcFileEntry>()
        while (true) {
            val answer = ask(PcMessage(PcMessageType.FILES_LIST, text = path, size = all.size.toLong()))
            val page = answer.entries.orEmpty()
            all += page
            if (page.isEmpty() || all.size >= answer.size) break
        }
        all
    }

    private suspend fun ask(question: PcMessage): PcMessage {
        val channel = ready ?: throw PcFileException(PcFileError.FAILED)
        val id = nextRequest.incrementAndGet()
        val answer = CompletableDeferred<PcMessage>()
        questions[id] = answer
        try {
            channel.write(question.copy(fileId = id))
            val message = withTimeoutOrNull(ANSWER_TIMEOUT_MS) { answer.await() }
                ?: throw PcFileException(PcFileError.FAILED)
            if (message.text.isNotEmpty()) throw PcFileException(message.text)
            return message
        } finally {
            questions.remove(id)
        }
    }

    /** @param toCache тимчасова копія, щоб одразу відкрити; інакше файл лягає в «Завантаження» */
    suspend fun fetch(path: String, toCache: Boolean): Uri = withContext(Dispatchers.IO) {
        val channel = ready ?: throw PcFileException(PcFileError.FAILED)
        val id = nextRequest.incrementAndGet()
        val download = Download(toCache)
        downloads[id] = download
        try {
            channel.write(PcMessage(PcMessageType.FILE_GET, fileId = id, text = path))
            download.done.await()
        } finally {
            // Якщо скасували, наступна частина файлу не знайде запису, і комп'ютер зупиниться
            downloads.remove(id)
        }
    }

    // Комп'ютер працює з файлами телефону

    private fun serve(channel: PcChannel, question: PcMessage) {
        scope.launch {
            try {
                try {
                    answer(channel, question)
                } catch (e: PcFileException) {
                    channel.write(PcMessage(PcMessageType.FILES_RESULT, fileId = question.fileId, text = e.code))
                } catch (e: SecurityException) {
                    channel.write(
                        PcMessage(PcMessageType.FILES_RESULT, fileId = question.fileId, text = PcFileError.DENIED)
                    )
                }
            } catch (e: IOException) {
                Log.w(TAG, "Cannot answer", e)
            }
        }
    }

    private suspend fun answer(channel: PcChannel, question: PcMessage) {
        val result = PcMessage(PcMessageType.FILES_RESULT, fileId = question.fileId)
        when (question.type) {
            PcMessageType.FILES_LIST -> {
                val (entries, total) = storage.list(question.text, question.size.toInt())
                channel.write(result.copy(size = total.toLong(), entries = entries))
            }
            PcMessageType.FILE_GET -> {
                val file = storage.resolve(question.text)
                if (!file.isFile) throw PcFileException(PcFileError.NOT_FOUND)
                sendFilesLock.withLock {
                    val input = try {
                        file.inputStream()
                    } catch (e: IOException) {
                        throw PcFileException(PcFileError.DENIED)
                    }
                    sendStream(channel, OutgoingFileInfo(file.name, file.length()), input, request = question.fileId)
                }
            }
            PcMessageType.FILES_NEW_FOLDER ->
                channel.write(result.copy(name = storage.newFolder(question.text, question.name)))
            PcMessageType.FILES_RENAME -> {
                storage.rename(question.text, question.name)
                channel.write(result)
            }
            PcMessageType.FILES_DELETE -> {
                storage.delete(question.text)
                channel.write(result)
            }
        }
    }

    /** Місце для файлу, що надходить: за нашим запитом, у вибрану папку або у «Завантаження». */
    private fun createIncoming(start: PcMessage): IncomingPcFile {
        val file = when {
            start.request != 0 -> {
                val download = downloads[start.request] ?: throw IOException("Cancelled")
                if (download.toCache) CachedPcFile(context, start.name, start.size)
                else DownloadedPcFile(context, start.name, start.size)
            }
            start.text.isNotEmpty() -> FolderPcFile(context, storage.folder(start.text), start.name, start.size)
            else -> DownloadedPcFile(context, start.name, start.size)
        }
        file.request = start.request
        return file
    }

    private fun failDownload(request: Int, code: String = PcFileError.FAILED) {
        downloads.remove(request)?.done?.completeExceptionally(PcFileException(code))
    }

    private fun restart(block: suspend () -> Unit) {
        val previous = job
        previous?.cancel()
        transport?.close()
        job = scope.launch {
            previous?.cancelAndJoin()
            block()
        }
    }

    /** @param quiet не показувати невдачу на екрані: повідомлення надсилав не користувач */
    private fun send(quiet: Boolean = false, action: suspend (PcChannel) -> Unit) {
        val channel = ready
        if (channel == null) {
            if (!quiet) PcBridge.transfer.value = "Комп'ютер не підключено"
            return
        }
        scope.launch(if (quiet) orderedDispatcher else Dispatchers.IO) {
            try {
                action(channel)
            } catch (e: IOException) {
                Log.w(TAG, "Send failed", e)
                if (!quiet) PcBridge.transfer.value = "Не вдалося надіслати"
            }
        }
    }

    private fun show(text: String) {
        if (!scope.isActive) return
        PcBridge.status.value = text
        onNotice(text)
    }

    // Додавання комп'ютера

    private suspend fun addPc(address: String): Boolean {
        show("З'єднання з $address...")
        try {
            val link = PcTransport.connect(address, expectedHash = null)
            transport = link
            coroutineContext.ensureActive()
            val channel = link.channel

            val deviceId = store.load()?.deviceId ?: PairingCrypto.encode(PairingCrypto.random(16))
            val nonce = PairingCrypto.random(32)
            val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}"
            channel.write(
                PcMessage(
                    PcMessageType.PAIR_START, deviceId = deviceId, name = deviceName,
                    text = PairingCrypto.encode(PcPairing.hash(nonce)),
                    items = if (PcBridge.googleToken != null) listOf("google") else emptyList()
                )
            )
            val nonceMessage = channel.expect(PcMessageType.PAIR_NONCE)
            val pcNonce = PairingCrypto.decode(nonceMessage.text)
            channel.write(PcMessage(PcMessageType.PAIR_REVEAL, text = PairingCrypto.encode(nonce)))

            val provider = PcBridge.googleToken
            if (provider != null && "google" in nonceMessage.items) {
                // Один акаунт Google на обох пристроях замінює код
                show("Вхід через Google...")
                if (!proveAccount(link, provider, GoogleSignIn.pairNonce(link.certificateHash, nonce, pcNonce))) {
                    show("Не вдалося підтвердити акаунт Google")
                    return false
                }
            } else if (!askUser(PcPairing.code(link.certificateHash, nonce, pcNonce))) {
                show("Комп'ютер не додано")
                return false
            } else {
                link.readTimeoutMs = CONFIRM_TIMEOUT_MS
                show("Підтвердіть код на комп'ютері")
            }
            channel.write(PcMessage(PcMessageType.PAIR_CONFIRM))
            val answer = channel.expect(PcMessageType.PAIRED)

            store.save(
                SavedPc(
                    name = answer.name,
                    addresses = (listOf(address) + answer.items).distinct(),
                    certificateHash = PairingCrypto.encode(link.certificateHash),
                    deviceId = deviceId,
                    token = answer.text
                )
            )
            PcBridge.pcName.value = answer.name
            return true
        } catch (e: DeniedException) {
            show("Комп'ютер відмовив. Натисніть на ньому «Додати телефон» і спробуйте ще раз")
        } catch (e: IOException) {
            Log.w(TAG, "Pairing failed", e)
            show("Не вдалося з'єднатися. Перевірте адресу, мережу та брандмауер Windows")
        } catch (e: IllegalArgumentException) {
            show("Неправильна адреса або відповідь комп'ютера")
        } finally {
            PcBridge.pairingRequest.value = null
            transport?.close()
        }
        return false
    }

    /** Взаємна перевірка: наш токен іде на комп'ютер, а його токен має бути з того ж акаунта й з тим самим nonce. */
    private suspend fun proveAccount(link: PcTransport, provider: suspend (String) -> String?, nonce: String): Boolean {
        val token = provider(nonce) ?: return false
        val own = GoogleSignIn.subOf(token) ?: return false
        link.readTimeoutMs = CONFIRM_TIMEOUT_MS
        link.channel.write(PcMessage(PcMessageType.PAIR_GOOGLE, text = token))
        val theirs = link.channel.expect(PcMessageType.PAIR_GOOGLE_OK).text
        val sub = withContext(Dispatchers.IO) { GoogleSignIn.verify(theirs, GoogleSignIn.DESKTOP_ID, nonce) }
        return sub != null && sub == own
    }

    private suspend fun askUser(code: String): Boolean {
        val answer = CompletableDeferred<Boolean>()
        pairingAnswer = answer
        PcBridge.pairingRequest.value = PcPairingRequest(code)
        show("Звірте код з комп'ютером")
        val accepted = withTimeoutOrNull(CONFIRM_TIMEOUT_MS.toLong()) { answer.await() }
        PcBridge.pairingRequest.value = null
        return accepted == true
    }

    /** Лише звичайні веб-адреси. Із фону Android може не дати відкрити вікно, тоді посилання лишається в буфері. */
    private fun openUrl(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme != "http" && uri.scheme != "https") return
        ClipSync.last = url
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Continuity Bridge", url))
        PcBridge.transfer.value = "Посилання з комп'ютера у буфері"
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: RuntimeException) {
            Log.i(TAG, "Cannot open link from background", e)
        }
    }

    private fun PcChannel.expect(type: String): PcMessage {
        val message = readMessage()
        if (message.type == PcMessageType.DENIED) throw DeniedException()
        if (message.type != type) throw IOException("Expected $type")
        return message
    }

    // Постійне з'єднання

    private suspend fun connectLoop() {
        var retryMs = MIN_RETRY_MS
        var failures = 0
        // Tailscale вмикаємо раз на обрив зв'язку: якщо його вимкнули навмисно, не сперечаємося
        var mayStartTailscale = true
        while (coroutineContext.isActive) {
            val pc = store.load()
            if (pc == null) {
                show("Комп'ютер ще не додано")
                return
            }
            try {
                show("Пошук комп'ютера ${pc.name}...")
                val channel = open(pc)
                if (channel != null) {
                    retryMs = MIN_RETRY_MS
                    failures = 0
                    mayStartTailscale = true
                    PcBridge.problem.value = null
                    runSession(channel)
                }
            } catch (e: DeniedException) {
                // Відмова на AUTH остаточна: ПК із перевіреним сертифікатом не знає нашого токена.
                // Тимчасова відмова буває лише під час додавання (addPc), там ключ не чіпаємо
                PeerLink.clear(context)
                PcBridge.problem.value = PcProblem.NOT_PAIRED
                show("${pc.name} більше не знає цей телефон. Додайте його знову")
                return
            } catch (e: IOException) {
                Log.i(TAG, "Connection closed", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                // Несподівана помилка рве лише це з'єднання, а не весь застосунок
                CrashLog.note(context, "link", e)
            } finally {
                ready = null
                PcBridge.isReady.value = false
                transport?.close()
            }
            coroutineContext.ensureActive()
            val tailscaleIsOff = pc.addresses.any(Tailscale::isAddress) && !Tailscale.isActive()
            if (tailscaleIsOff && mayStartTailscale) {
                mayStartTailscale = false
                if (startTailscale()) continue
            }
            val online = context.getSystemService(ConnectivityManager::class.java).activeNetwork != null
            val problem = when {
                !online -> PcProblem.NO_NETWORK
                tailscaleIsOff && Tailscale.openIntent(context) != null -> PcProblem.TAILSCALE_OFF
                else -> PcProblem.NOT_FOUND
            }
            PcBridge.problem.value = problem
            show(
                if (problem == PcProblem.TAILSCALE_OFF) "${pc.name} поруч не знайдено. Якщо ви не вдома, увімкніть Tailscale"
                else "Немає зв'язку з ${pc.name}. Повтор через ${retryMs / 1000} с"
            )
            val networkChanged = withTimeoutOrNull(retryMs) { wake.receive() } != null
            if (!networkChanged) failures++
            retryMs = if (networkChanged) MIN_RETRY_MS
            else (retryMs * 2).coerceAtMost(if (failures > LONG_RETRY_AFTER) LONG_RETRY_MS else MAX_RETRY_MS)
        }
    }

    private suspend fun startTailscale(): Boolean {
        if (Tailscale.openIntent(context) == null) return false
        show("Вмикаю Tailscale...")
        Tailscale.requestConnect(context)
        return withTimeoutOrNull(TAILSCALE_START_MS) {
            while (!Tailscale.isActive()) delay(500)
            true
        } == true
    }

    /**
     * Пробує всі шляхи водночас: збережені домашні адреси, пошук у мережі
     * (адреса могла змінитися) і трохи згодом Tailscale.
     */
    private suspend fun open(pc: SavedPc): PcChannel? {
        // Старі сигнали про зміну мережі вже не потрібні: саме її зараз і пробуємо
        wake.tryReceive()
        val race = Race(PairingCrypto.decode(pc.certificateHash))
        for (address in pc.addresses) {
            race.enter(if (Tailscale.isAddress(address)) TAILSCALE_DELAY_MS else 0) { address }
        }
        race.enter(0) {
            PcDiscovery.find(pc.certificateHash, DISCOVERY_MS).firstOrNull()?.address
                ?.takeIf { it !in pc.addresses }
        }
        race.enter(RELAY_DELAY_MS) { if (Relay.fresh(context, pc.relayKey)) Relay.ADDRESS else null }
        val (address, link) = race.result() ?: return null
        transport = link
        coroutineContext.ensureActive()
        link.channel.write(PcMessage(PcMessageType.AUTH, deviceId = pc.deviceId, text = pc.token))
        val answer = link.channel.expect(PcMessageType.READY)
        link.readTimeoutMs = READ_TIMEOUT_MS

        // Нові адреси комп'ютера запам'ятовуємо, найсвіжіші першими
        val addresses = (listOf(address) + answer.items + pc.addresses).filter { it != Relay.ADDRESS }.distinct().take(MAX_ADDRESSES)
        if (addresses != pc.addresses) store.save(pc.copy(name = answer.name, addresses = addresses))
        viaRelay = address == Relay.ADDRESS
        if (!viaRelay) homeCheckMs = MIN_HOME_CHECK_MS
        PcBridge.route.value = when {
            address == Relay.ADDRESS -> "через інтернет"
            Tailscale.isAddress(address) -> "Tailscale"
            else -> "домашня мережа"
        }
        show("Підключено: ${answer.name}")
        return link.channel
    }

    /** Змагання адрес: перша, що відповіла з правильним сертифікатом, перемагає, решта закривається. */
    private inner class Race(private val certificateHash: ByteArray) {
        private val winner = CompletableDeferred<Pair<String, PcTransport>?>()

        // Одиниця — за самих організаторів: поки додаємо учасників, змагання не скінчиться
        private val running = AtomicInteger(1)

        fun enter(delayMs: Long, findAddress: () -> String?) {
            running.incrementAndGet()
            scope.launch {
                try {
                    delay(delayMs)
                    val address = if (winner.isCompleted) null else findAddress()
                    if (address != null && !winner.isCompleted) {
                        val link = PcTransport.connect(address, certificateHash)
                        if (!winner.complete(address to link)) link.close()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.i(TAG, "No answer from an address", e)
                } finally {
                    leave()
                }
            }
        }

        private fun leave() {
            if (running.decrementAndGet() == 0) winner.complete(null)
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        suspend fun result(): Pair<String, PcTransport>? {
            leave()
            // Хоч би що зависло в одному з шляхів, пошук має йти далі
            val limit = scope.launch {
                delay(OPEN_TIMEOUT_MS)
                winner.complete(null)
            }
            try {
                return winner.await()
            } catch (e: CancellationException) {
                // Нас зупинили: переможця, якщо він устиг з'явитися, вже ніхто не забере
                if (!winner.complete(null)) winner.getCompleted()?.second?.close()
                throw e
            } finally {
                limit.cancel()
            }
        }
    }

    @Volatile private var viaRelay = false

    /** Росте між спробами й скидається лише прямим з'єднанням, щоб невдалий перехід не смикав зв'язок. */
    private var homeCheckMs = MIN_HOME_CHECK_MS

    /** Вдома пряме з'єднання в рази швидше за посередника, тож повертаємось на нього, щойно комп'ютер стає досяжним. */
    private suspend fun returnHome(busy: () -> Boolean) {
        while (true) {
            // Нова мережа (наприклад, домашній Wi-Fi) будить одразу
            withTimeoutOrNull(homeCheckMs) { wake.receive() }
            homeCheckMs = (homeCheckMs * 2).coerceAtMost(MAX_HOME_CHECK_MS)
            if (busy()) continue
            val pc = store.load() ?: return
            if (!isNear(pc) || busy()) continue
            Log.i(TAG, "PC is near, leaving the relay")
            transport?.close()
            retryNow()
            return
        }
    }

    private fun isNear(pc: SavedPc): Boolean {
        val found = PcDiscovery.find(pc.certificateHash, DISCOVERY_MS).map { it.address }
        return (found + pc.addresses).distinct().filterNot { Tailscale.isAddress(it) }.any { address ->
            runCatching { PcTransport.connect(address, PairingCrypto.decode(pc.certificateHash)).close() }.isSuccess
        }
    }

    private suspend fun runSession(channel: PcChannel) {
        val incoming = mutableMapOf<Int, IncomingPcFile>()
        ready = channel
        PcBridge.isReady.value = true
        onReady()
        val ping = scope.launch {
            try {
                while (true) {
                    delay(PING_MS)
                    channel.write(PcMessage(PcMessageType.PING))
                }
            } catch (e: IOException) {
                transport?.close()
            }
        }
        val home = scope.launch {
            if (viaRelay) returnHome { incoming.isNotEmpty() || outgoing.isNotEmpty() || downloads.isNotEmpty() }
        }
        try {
            while (true) {
                coroutineContext.ensureActive()
                when (val frame = channel.read()) {
                    is ChunkFrame -> receiveChunk(channel, incoming, frame)
                    is MessageFrame -> try {
                        handle(channel, incoming, frame.message)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: RuntimeException) {
                        // Одна невдала команда (наприклад, Android не дав буфер) не має рвати зв'язок
                        CrashLog.note(context, "command ${frame.message.type}", e)
                    }
                }
            }
        } finally {
            ping.cancel()
            home.cancel()
            incoming.values.forEach { it.abort() }
            outgoing.clear()
            questions.values.forEach { it.completeExceptionally(PcFileException(PcFileError.FAILED)) }
            downloads.keys.forEach { failDownload(it) }
        }
    }

    private fun handle(channel: PcChannel, incoming: MutableMap<Int, IncomingPcFile>, message: PcMessage) {
        val id = message.fileId
        when (message.type) {
            PcMessageType.PING -> channel.write(PcMessage(PcMessageType.PONG))
            PcMessageType.RELAY_KEY -> {
                Relay.keyConfirmed()
                store.load()?.let {
                    if (it.relayKey != message.text) store.save(it.copy(relayKey = message.text))
                }
            }
            PcMessageType.CLIPBOARD -> {
                ClipSync.last = message.text
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Continuity Bridge", message.text))
                PcBridge.transfer.value = "Отримано буфер з комп'ютера"
            }
            // ПК знайомить пристрої для прямого каналу
            PcMessageType.PEER_INFO -> PeerInfo.parse(message.text)?.let { info ->
                PeerLink.configure(info) { store.load() != null }
            }
            PcMessageType.PHONE_STATE -> message.text.split("|").let { p ->
                val pct = p.getOrNull(1)?.toIntOrNull()
                if (p.size >= 3 && pct != null) PcBridge.phone.value = Triple(p[0], pct, p[2] == "CHARGING")
            }
            PcMessageType.OPEN -> NotificationBridge.open(message.key)
            PcMessageType.DISMISS -> NotificationBridge.dismiss(message.key)
            PcMessageType.OPEN_URL -> openUrl(message.text)
            PcMessageType.CALL_ANSWER, PcMessageType.CALL_REJECT, PcMessageType.CALL_SILENCE ->
                onCallCommand(message.type)
            PcMessageType.FILE_START -> guardFile(channel, incoming, id, message.name) {
                incoming[id] = createIncoming(message)
            }
            PcMessageType.FILE_END -> incoming[id]?.let { file ->
                guardFile(channel, incoming, id, file.name) {
                    val uri = file.finish()
                    incoming.remove(id)
                    downloads.remove(file.request)?.done?.complete(uri)
                    PcBridge.transfer.value = "Отримано: ${file.name}"
                    channel.write(PcMessage(PcMessageType.FILE_DONE, fileId = id))
                }
            }
            PcMessageType.FILE_CANCEL -> incoming.remove(id)?.let { file ->
                file.abort()
                failDownload(file.request)
                PcBridge.transfer.value = "Комп'ютер скасував: ${file.name}"
            }
            PcMessageType.FILE_DONE -> outgoing.remove(id)?.let {
                PcBridge.transfer.value = "Надіслано: $it"
                PcBridge.sentFiles.value++
            }
            PcMessageType.FILES_RESULT -> {
                questions.remove(id)?.complete(message)
                failDownload(id, message.text.ifEmpty { PcFileError.FAILED })
            }
            PcMessageType.FILES_LIST, PcMessageType.FILE_GET, PcMessageType.FILES_NEW_FOLDER,
            PcMessageType.FILES_RENAME, PcMessageType.FILES_DELETE -> serve(channel, message)
            PcMessageType.SHARED_FOLDER -> if (message.text.startsWith(SHARED_FOLDER_PREFIX)) {
                store.load()?.let { store.save(it.copy(sharedFolder = message.text)) }
                PcBridge.sharedFolder.value = message.text
            }
            PcMessageType.FILE_FAILED -> outgoing.remove(id)?.let {
                PcBridge.transfer.value = "Комп'ютер не зміг зберегти: $it"
            }
        }
    }

    // Файли

    private fun receiveChunk(channel: PcChannel, incoming: MutableMap<Int, IncomingPcFile>, chunk: ChunkFrame) {
        val file = incoming[chunk.fileId] ?: return
        guardFile(channel, incoming, chunk.fileId, file.name) {
            if (file.request != 0 && !downloads.containsKey(file.request)) throw IOException("Cancelled")
            val before = file.percent
            file.write(chunk.data)
            if (file.percent != before) {
                PcBridge.transfer.value = "Отримання: ${file.name} — ${file.percent}%"
            }
        }
    }

    /** Помилка з одним файлом (наприклад, брак місця) не має розривати з'єднання. */
    private fun guardFile(
        channel: PcChannel, incoming: MutableMap<Int, IncomingPcFile>, id: Int, name: String, action: () -> Unit
    ) {
        try {
            action()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Cannot receive file", e)
            incoming.remove(id)?.let { file ->
                file.abort()
                failDownload(file.request)
            }
            PcBridge.transfer.value = "Не вдалося отримати: $name"
            channel.write(PcMessage(PcMessageType.FILE_FAILED, fileId = id))
        }
    }

    private suspend fun sendFile(channel: PcChannel, uri: Uri, folder: String) {
        val info = try {
            context.fileInfo(uri)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cannot read file info", e)
            OutgoingFileInfo("file", -1)
        }
        val input = try {
            context.contentResolver.openInputStream(uri)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot open file", e)
            null
        }
        if (input == null) {
            PcBridge.transfer.value = "Не вдалося відкрити: ${info.name}"
            return
        }
        sendStream(channel, info, input, folder)
    }

    /**
     * @param folder папка комп'ютера або "", тоді він вибирає місце сам
     * @param request на який FILE_GET це відповідь
     */
    private suspend fun sendStream(
        channel: PcChannel, info: OutgoingFileInfo, input: InputStream, folder: String = "", request: Int = 0
    ) {
        val id = nextFileId.incrementAndGet()
        input.use {
            outgoing[id] = info.name
            channel.write(
                PcMessage(
                    PcMessageType.FILE_START, fileId = id, name = info.name, size = info.size,
                    text = folder, request = request
                )
            )
            val buffer = ByteArray(PcChannel.CHUNK_SIZE)
            var sent = 0L
            var percent = -1
            while (true) {
                coroutineContext.ensureActive()
                // Комп'ютер повідомив про помилку, далі надсилати немає сенсу
                if (!outgoing.containsKey(id)) return
                val count = try {
                    input.read(buffer)
                } catch (e: IOException) {
                    Log.w(TAG, "Cannot read file", e)
                    outgoing.remove(id)
                    channel.write(PcMessage(PcMessageType.FILE_CANCEL, fileId = id))
                    PcBridge.transfer.value = "Не вдалося прочитати: ${info.name}"
                    return
                }
                if (count < 0) break
                channel.writeChunk(id, buffer, count)
                sent += count
                val now = if (info.size > 0) (sent * 100 / info.size).toInt() else 0
                if (now != percent) {
                    percent = now
                    PcBridge.transfer.value =
                        "Надсилання: ${info.name}" + if (info.size > 0) " — $percent%" else ""
                }
            }
            channel.write(PcMessage(PcMessageType.FILE_END, fileId = id))
        }
    }
}
