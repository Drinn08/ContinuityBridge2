package com.ecosystem.continuity.pc

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** Доданий комп'ютер: за якими адресами шукати, який у нього сертифікат і наш секретний токен. */
@Serializable
data class SavedPc(
    val name: String,
    val addresses: List<String>,
    val certificateHash: String,
    val deviceId: String,
    val token: String,
    /** Посилання на спільну папку Google Диска, якщо її створено. */
    val sharedFolder: String = "",
    /** Перепустка до посередника поза домом, її видає сам комп'ютер. */
    val relayKey: String = ""
)

/** Файл лежить у noBackupFilesDir, щоб токен не потрапляв у резервні копії. */
class PcStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "pc.json"))

    fun load(): SavedPc? = runCatching {
        Json.decodeFromString<SavedPc>(String(file.readFully(), Charsets.UTF_8))
    }.getOrNull()

    fun save(pc: SavedPc) {
        val stream = file.startWrite()
        try {
            stream.write(Json.encodeToString(pc).toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    fun clear() = file.delete()
}
