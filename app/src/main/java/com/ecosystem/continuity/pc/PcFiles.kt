package com.ecosystem.continuity.pc

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.io.OutputStream

fun mimeType(name: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        ?: "application/octet-stream"

/** Файл з комп'ютера. До завершення його не видно іншим програмам. */
abstract class IncomingPcFile(name: String, private val size: Long) {
    /** На яке наше запитання це відповідь; 0 — комп'ютер надіслав сам. */
    var request = 0
    private var received = 0L

    val name = name.substringAfterLast('/').substringAfterLast('\\').trim().ifEmpty { "file" }
    val percent: Int get() = if (size > 0) (received * 100 / size).toInt() else 0

    protected abstract val output: OutputStream

    fun write(data: ByteArray) {
        received += data.size
        if (received > size) throw IOException("File is larger than declared")
        output.write(data)
    }

    fun finish(): Uri {
        if (received != size) throw IOException("File is incomplete")
        output.close()
        return publish()
    }

    /** Видаляє недоотриманий файл. */
    fun abort() {
        runCatching { output.close() }
        runCatching { discard() }
    }

    protected abstract fun publish(): Uri
    protected abstract fun discard()
}

/** Звичайне місце: Завантаження/Continuity Bridge. Дозволів не потребує. */
class DownloadedPcFile(context: Context, name: String, size: Long) : IncomingPcFile(name, size) {
    private val resolver = context.contentResolver
    private val uri: Uri = resolver.insert(
        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, this@DownloadedPcFile.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType(this@DownloadedPcFile.name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Continuity Bridge")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
    ) ?: throw IOException("Cannot create file")
    override val output: OutputStream = resolver.openOutputStream(uri) ?: throw IOException("Cannot open file")

    override fun publish(): Uri {
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    }

    override fun discard() {
        resolver.delete(uri, null, null)
    }
}

/** Файл у конкретній папці телефону, яку вибрали на комп'ютері. */
class FolderPcFile(private val context: Context, private val folder: File, name: String, size: Long) :
    IncomingPcFile(name, size) {
    private val temporary = PhoneStorage.cleanUp(folder).let { File.createTempFile(".continuity", ".part", folder) }
    override val output: OutputStream = temporary.outputStream()

    override fun publish(): Uri {
        if (!PhoneStorage.isPlainName(name)) throw IOException("Bad name")
        val target = PhoneStorage.freeFile(folder, name)
        if (!temporary.renameTo(target)) throw IOException("Cannot rename")
        PhoneStorage.rescan(context, target)
        return Uri.fromFile(target)
    }

    override fun discard() {
        temporary.delete()
    }
}

/** Тимчасова копія, щоб одразу відкрити файл комп'ютера в іншому застосунку. */
class CachedPcFile(private val context: Context, name: String, size: Long) : IncomingPcFile(name, size) {
    private companion object {
        const val KEEP_MS = 24 * 60 * 60 * 1000L
    }

    private val file: File
    override val output: OutputStream

    init {
        val root = File(context.cacheDir, "pc")
        // Давні копії вже ніхто не читає
        root.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > KEEP_MS }
            ?.forEach { it.deleteRecursively() }
        val folder = File(root, System.nanoTime().toString())
        if (!folder.mkdirs()) throw IOException("Cannot create folder")
        if (!PhoneStorage.isPlainName(this.name)) throw IOException("Bad name")
        file = File(folder, this.name)
        output = file.outputStream()
    }

    override fun publish(): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    override fun discard() {
        file.parentFile?.deleteRecursively()
    }
}

class OutgoingFileInfo(val name: String, /** -1, якщо розмір невідомий */ val size: Long)

fun Context.fileInfo(uri: Uri): OutgoingFileInfo {
    contentResolver.query(
        uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null
    )?.use { cursor ->
        if (cursor.moveToFirst()) {
            val name = cursor.getString(0) ?: "file"
            return OutgoingFileInfo(name, if (cursor.isNull(1)) -1 else cursor.getLong(1))
        }
    }
    return OutgoingFileInfo(uri.lastPathSegment ?: "file", -1)
}
