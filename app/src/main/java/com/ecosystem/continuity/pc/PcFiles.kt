package com.ecosystem.continuity.pc

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.IOException

/** Файл з комп'ютера. До завершення його не видно іншим програмам. */
class IncomingPcFile(context: Context, name: String, private val size: Long) {
    private val resolver = context.contentResolver
    private val uri: Uri
    private val output: java.io.OutputStream
    private var received = 0L

    val name = name.substringAfterLast('/').substringAfterLast('\\').trim().ifEmpty { "file" }
    val percent: Int get() = if (size > 0) (received * 100 / size).toInt() else 0

    init {
        val extension = this.name.substringAfterLast('.', "").lowercase()
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, this@IncomingPcFile.name)
            put(
                MediaStore.MediaColumns.MIME_TYPE,
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
            )
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Continuity Bridge")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Cannot create file")
        output = resolver.openOutputStream(uri) ?: throw IOException("Cannot open file")
    }

    fun write(data: ByteArray) {
        received += data.size
        if (received > size) throw IOException("File is larger than declared")
        output.write(data)
    }

    fun finish() {
        if (received != size) throw IOException("File is incomplete")
        output.close()
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }

    /** Видаляє недоотриманий файл. */
    fun abort() {
        runCatching { output.close() }
        runCatching { resolver.delete(uri, null, null) }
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
