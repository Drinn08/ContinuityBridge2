package com.ecosystem.continuity.pc

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import com.ecosystem.continuity.core.PairingCrypto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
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
        const val MAX_NOTIFICATION_LENGTH = 500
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

    fun stop() {
        scope.cancel()
        transport?.close()
    }

    fun answerPairing(accepted: Boolean) {
        pairingAnswer?.complete(accepted)
    }

    fun lockPc() = send { it.write(PcMessage(PcMessageType.LOCK)) }

    fun sendClipboard(text: String) = send {
        try {
            it.write(PcMessage(PcMessageType.CLIPBOARD, text = text))
            PcBridge.transfer.value = "Буфер надіслано"
        } catch (e: MessageTooLargeException) {
            PcBridge.transfer.value = "Завеликий текст для буфера"
        }
    }

    fun sendNotification(title: String, text: String) = send(quiet = true) {
        it.write(
            PcMessage(
                PcMessageType.NOTIFICATION,
                name = title.take(MAX_NOTIFICATION_LENGTH), text = text.take(MAX_NOTIFICATION_LENGTH)
            )
        )
    }

    fun sendCall(state: String, caller: String) = send(quiet = true) {
        it.write(PcMessage(PcMessageType.CALL, name = caller, text = state))
    }

    fun sendFiles(uris: List<Uri>) = send { channel ->
        sendFilesLock.withLock { uris.forEach { sendFile(channel, it) } }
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
                    text = PairingCrypto.encode(PcPairing.hash(nonce))
                )
            )
            val pcNonce = PairingCrypto.decode(channel.expect(PcMessageType.PAIR_NONCE).text)
            channel.write(PcMessage(PcMessageType.PAIR_REVEAL, text = PairingCrypto.encode(nonce)))

            if (!askUser(PcPairing.code(link.certificateHash, nonce, pcNonce))) {
                show("Комп'ютер не додано")
                return false
            }
            link.readTimeoutMs = CONFIRM_TIMEOUT_MS
            channel.write(PcMessage(PcMessageType.PAIR_CONFIRM))
            show("Підтвердіть код на комп'ютері")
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

    private suspend fun askUser(code: String): Boolean {
        val answer = CompletableDeferred<Boolean>()
        pairingAnswer = answer
        PcBridge.pairingRequest.value = PcPairingRequest(code)
        show("Звірте код з комп'ютером")
        val accepted = withTimeoutOrNull(CONFIRM_TIMEOUT_MS.toLong()) { answer.await() }
        PcBridge.pairingRequest.value = null
        return accepted == true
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
                    runSession(channel)
                }
            } catch (e: DeniedException) {
                show("${pc.name} більше не знає цей телефон. Забудьте комп'ютер і додайте його знову")
                return
            } catch (e: IOException) {
                Log.i(TAG, "Connection closed", e)
            } finally {
                ready = null
                PcBridge.isReady.value = false
                transport?.close()
            }
            coroutineContext.ensureActive()
            show("Немає зв'язку з ${pc.name}. Повтор через ${retryMs / 1000} с")
            delay(retryMs)
            retryMs = (retryMs * 2).coerceAtMost(MAX_RETRY_MS)
        }
    }

    /** Пробує всі відомі адреси: вдома спрацює локальна, поза домом — Tailscale. */
    private suspend fun open(pc: SavedPc): PcChannel? {
        for (address in pc.addresses) {
            coroutineContext.ensureActive()
            try {
                val link = PcTransport.connect(address, PairingCrypto.decode(pc.certificateHash))
                transport = link
                coroutineContext.ensureActive()
                link.channel.write(PcMessage(PcMessageType.AUTH, deviceId = pc.deviceId, text = pc.token))
                val answer = link.channel.expect(PcMessageType.READY)
                link.readTimeoutMs = READ_TIMEOUT_MS

                // Адреса, що спрацювала, першою; нові адреси комп'ютера запам'ятовуємо
                val addresses = (listOf(address) + answer.items + pc.addresses).distinct().take(8)
                if (addresses != pc.addresses) store.save(pc.copy(name = answer.name, addresses = addresses))
                show("Підключено: ${answer.name}")
                return link.channel
            } catch (e: DeniedException) {
                throw e
            } catch (e: IOException) {
                Log.i(TAG, "No answer from a saved address", e)
                transport?.close()
            }
        }
        return null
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
        try {
            while (true) {
                coroutineContext.ensureActive()
                when (val frame = channel.read()) {
                    is ChunkFrame -> receiveChunk(channel, incoming, frame)
                    is MessageFrame -> handle(channel, incoming, frame.message)
                }
            }
        } finally {
            ping.cancel()
            incoming.values.forEach { it.abort() }
            outgoing.clear()
        }
    }

    private fun handle(channel: PcChannel, incoming: MutableMap<Int, IncomingPcFile>, message: PcMessage) {
        val id = message.fileId
        when (message.type) {
            PcMessageType.CLIPBOARD -> {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Continuity Bridge", message.text))
                PcBridge.transfer.value = "Отримано буфер з комп'ютера"
            }
            PcMessageType.CALL_ANSWER, PcMessageType.CALL_REJECT, PcMessageType.CALL_SILENCE ->
                onCallCommand(message.type)
            PcMessageType.FILE_START -> guardFile(channel, incoming, id, message.name) {
                incoming[id] = IncomingPcFile(context, message.name, message.size)
            }
            PcMessageType.FILE_END -> incoming[id]?.let { file ->
                guardFile(channel, incoming, id, file.name) {
                    file.finish()
                    incoming.remove(id)
                    PcBridge.transfer.value = "Отримано: ${file.name}"
                    channel.write(PcMessage(PcMessageType.FILE_DONE, fileId = id))
                }
            }
            PcMessageType.FILE_CANCEL -> incoming.remove(id)?.abort()
            PcMessageType.FILE_DONE -> outgoing.remove(id)?.let { PcBridge.transfer.value = "Надіслано: $it" }
            PcMessageType.FILE_FAILED -> outgoing.remove(id)?.let {
                PcBridge.transfer.value = "Комп'ютер не зміг зберегти: $it"
            }
        }
    }

    // Файли

    private fun receiveChunk(channel: PcChannel, incoming: MutableMap<Int, IncomingPcFile>, chunk: ChunkFrame) {
        val file = incoming[chunk.fileId] ?: return
        guardFile(channel, incoming, chunk.fileId, file.name) {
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
            incoming.remove(id)?.abort()
            PcBridge.transfer.value = "Не вдалося отримати: $name"
            channel.write(PcMessage(PcMessageType.FILE_FAILED, fileId = id))
        }
    }

    private suspend fun sendFile(channel: PcChannel, uri: Uri) {
        val id = nextFileId.incrementAndGet()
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

        input.use {
            outgoing[id] = info.name
            channel.write(PcMessage(PcMessageType.FILE_START, fileId = id, name = info.name, size = info.size))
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
