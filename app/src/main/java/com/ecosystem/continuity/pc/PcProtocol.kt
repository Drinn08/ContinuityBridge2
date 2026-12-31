package com.ecosystem.continuity.pc

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Типи повідомлень. Мають збігатися з MessageType у програмі для Windows (windows/app/Wire.cs). */
object PcMessageType {
    const val PAIR_START = "PAIR_START"
    const val PAIR_NONCE = "PAIR_NONCE"
    const val PAIR_REVEAL = "PAIR_REVEAL"
    const val PAIR_CONFIRM = "PAIR_CONFIRM"
    const val PAIRED = "PAIRED"
    /** Посилання, яке треба відкрити на іншому пристрої: text - адреса http або https. */
    const val OPEN_URL = "OPEN_URL"
    /** Вхід через Google замість коду: токен телефону й токен комп'ютера з однаковим nonce сполучення. */
    const val PAIR_GOOGLE = "PAIR_GOOGLE"
    const val PAIR_GOOGLE_OK = "PAIR_GOOGLE_OK"
    const val AUTH = "AUTH"
    const val READY = "READY"
    const val DENIED = "DENIED"
    const val PING = "PING"

    /** Відповідь на PING комп'ютера: доводить, що телефон живий, навіть коли його власні таймери сплять. */
    const val PONG = "PONG"

    /** Перепустка до посередника поза домом: text. Токен Google без вікна застосунку не оновити, а вона діє завжди. */
    const val RELAY_KEY = "RELAY_KEY"

    /** Заряд телефону: size — відсотки, text — CHARGING, якщо заряджається. */
    const val BATTERY = "BATTERY"
    /** Збій застосунку на цьому пристрої: text — стек. */
    const val CRASH = "CRASH"
    const val CLIPBOARD = "CLIPBOARD"
    const val LOCK = "LOCK"
    const val SET_SCALE = "SET_SCALE"
    /** Планшет просить ПК перемкнути мишу й клавіатуру на себе. */
    const val TABLET_INPUT = "TABLET_INPUT"
    const val PHONE_STATE = "PHONE_STATE"
    const val PEER_INFO = "PEER_INFO"
    const val NOTIFICATION = "NOTIFICATION"
    const val CALL = "CALL"
    const val CALL_ANSWER = "CALL_ANSWER"
    const val CALL_REJECT = "CALL_REJECT"
    const val CALL_SILENCE = "CALL_SILENCE"

    /** Комп'ютер просить відкрити сповіщення на цьому пристрої: key — його ключ. */
    const val OPEN = "OPEN"
    const val DISMISS = "DISMISS"
    const val FILE_START = "FILE_START"
    const val FILE_END = "FILE_END"
    const val FILE_CANCEL = "FILE_CANCEL"
    const val FILE_DONE = "FILE_DONE"
    const val FILE_FAILED = "FILE_FAILED"

    // Файлова система. Відповідь FILES_RESULT має той самий fileId; text — код помилки PcFileError
    const val FILES_LIST = "FILES_LIST"
    const val FILES_RESULT = "FILES_RESULT"
    const val FILE_GET = "FILE_GET"
    const val FILES_DELETE = "FILES_DELETE"
    const val FILES_RENAME = "FILES_RENAME"
    const val FILES_NEW_FOLDER = "FILES_NEW_FOLDER"

    /** Посилання на спільну папку Google Диска. */
    const val SHARED_FOLDER = "SHARED_FOLDER"

    // Пошук у домашній мережі, окремі пакети UDP. text — хеш сертифіката комп'ютера
    /** Звук планшета на комп'ютер: text = "pcm16;частота;канали", далі ChunkFrame з fileId = AUDIO_STREAM_ID. */
    const val AUDIO_START = "AUDIO_START"
    const val AUDIO_STOP = "AUDIO_STOP"
    const val AUDIO_STREAM_ID = 0x41554449

    const val DISCOVER = "DISCOVER"
    const val FOUND = "FOUND"
}

/** Один рядок переліку файлів. */
@Serializable
data class PcFileEntry(
    val name: String,
    /** Гарна назва кореневої папки, інакше порожньо. */
    val label: String = "",
    val dir: Boolean = false,
    val size: Long = 0,
    /** Мілісекунди від 1970 року. */
    val time: Long = 0
)

/** Повідомлення JSON. Назви полів є частиною протоколу. */
@Serializable
data class PcMessage(
    val type: String,
    val deviceId: String = "",
    val name: String = "",
    val text: String = "",
    /** NOTIFICATION і OPEN: ключ сповіщення на пристрої. */
    val key: String = "",
    val fileId: Int = 0,
    /** Розмір файлу, заряд у відсотках, а для NOTIFICATION час появи в мілісекундах від 1970 року. */
    val size: Long = 0,
    val items: List<String> = emptyList(),
    /** FILE_START: на який FILE_GET це відповідь; 0 — файл надіслали самі. */
    val request: Int = 0,
    val entries: List<PcFileEntry>? = null
)

/** Повідомлення як байти JSON, однаково для з'єднання і для пошуку. */
object PcMessageCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(message: PcMessage): ByteArray = json.encodeToString(message).toByteArray(Charsets.UTF_8)

    fun decode(data: ByteArray, offset: Int, length: Int): PcMessage =
        try {
            json.decodeFromString<PcMessage>(String(data, offset, length, Charsets.UTF_8))
        } catch (e: IllegalArgumentException) {
            throw IOException("Bad message", e)
        }
}

sealed interface PcFrame
class MessageFrame(val message: PcMessage) : PcFrame
class ChunkFrame(val fileId: Int, val data: ByteArray) : PcFrame

/**
 * Кадри поверх потоку: 4 байти довжини (big-endian), байт виду, вміст.
 * Читає один потік виконання; записувати можна з кількох.
 */
class PcChannel(input: InputStream, private val output: OutputStream) {
    companion object {
        const val CHUNK_SIZE = 64 * 1024
        private const val MAX_FRAME = 1024 * 1024
        private const val KIND_MESSAGE: Byte = 1
        private const val KIND_CHUNK: Byte = 2
    }

    private val input = DataInputStream(input)

    fun write(message: PcMessage) {
        val bytes = PcMessageCodec.encode(message)
        if (bytes.size + 1 > MAX_FRAME) throw MessageTooLargeException()
        writeFrame(ByteBuffer.allocate(5 + bytes.size).putInt(1 + bytes.size).put(KIND_MESSAGE).put(bytes))
    }

    fun writeChunk(fileId: Int, data: ByteArray, count: Int) {
        writeFrame(
            ByteBuffer.allocate(9 + count).putInt(5 + count).put(KIND_CHUNK).putInt(fileId).put(data, 0, count)
        )
    }

    @Synchronized
    private fun writeFrame(frame: ByteBuffer) {
        output.write(frame.array())
        output.flush()
    }

    fun read(): PcFrame {
        val length = input.readInt()
        if (length !in 1..MAX_FRAME) throw IOException("Bad frame length")
        val body = ByteArray(length).also(input::readFully)
        return when {
            body[0] == KIND_MESSAGE -> MessageFrame(PcMessageCodec.decode(body, 1, length - 1))
            body[0] == KIND_CHUNK && length >= 5 ->
                ChunkFrame(ByteBuffer.wrap(body, 1, 4).int, body.copyOfRange(5, length))
            else -> throw IOException("Unknown frame")
        }
    }

    fun readMessage(): PcMessage =
        (read() as? MessageFrame)?.message ?: throw IOException("Expected a message")
}

class MessageTooLargeException : IOException("Message is too large")

/**
 * Код підтвердження. Спершу надсилаємо хеш свого випадкового числа, і лише отримавши
 * число комп'ютера, розкриваємо своє. Тому той, хто втрутився в з'єднання, не може
 * підібрати числа так, щоб коди на обох екранах збіглися.
 */
object PcPairing {
    fun hash(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").apply { parts.forEach(::update) }.digest()

    fun code(certificateHash: ByteArray, phoneNonce: ByteArray, pcNonce: ByteArray): String {
        val hash = hash("continuity-code".toByteArray(), certificateHash, phoneNonce, pcNonce)
        val number = (ByteBuffer.wrap(hash).int.toLong() and 0xFFFFFFFFL) % 1_000_000
        val digits = number.toString().padStart(6, '0')
        return "${digits.take(3)} ${digits.drop(3)}"
    }
}
