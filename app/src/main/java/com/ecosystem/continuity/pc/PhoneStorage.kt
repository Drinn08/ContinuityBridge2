package com.ecosystem.continuity.pc

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File
import java.io.IOException

/** Чому не вийшло. Мають збігатися з FileError у програмі для Windows. */
object PcFileError {
    const val NO_ACCESS = "NO_ACCESS"
    const val NOT_FOUND = "NOT_FOUND"
    const val DENIED = "DENIED"
    const val FAILED = "FAILED"
}

class PcFileException(val code: String) : IOException(code)

/** Сховище, яке видно комп'ютеру: пам'ять телефону або картка. */
class StorageRoot(val key: String, val label: String, val folder: File)

/**
 * Файли телефону для комп'ютера. Шлях має вигляд «сховище/папка/файл»: перша частина — ключ сховища,
 * тому назвати місце поза ним неможливо, а «..» і посилання назовні відкидаються.
 */
class PhoneStorage(private val context: Context, private val roots: () -> List<StorageRoot> = { systemRoots(context) }) {
    companion object {
        const val PAGE_SIZE = 1000

        fun isAllowed(): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()

        private fun systemRoots(context: Context): List<StorageRoot> {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !isAllowed()) {
                throw PcFileException(PcFileError.NO_ACCESS)
            }
            return context.getSystemService(StorageManager::class.java).storageVolumes.mapNotNull { volume ->
                val folder = volume.directory ?: return@mapNotNull null
                val key = if (volume.isPrimary) "internal" else volume.uuid ?: return@mapNotNull null
                StorageRoot(key, volume.getDescription(context), folder)
            }
        }

        /** Назва одного файлу чи папки, а не шлях. */
        fun isPlainName(name: String): Boolean =
            name.isNotBlank() && name != "." && name != ".." && name.length <= 255 &&
                name.none { it == '/' || it == '\\' || it.code < 32 }

        /** Якщо Android закрив застосунок посеред передачі, недокачаний файл лишався назавжди. Чіпаємо лише свої й лише давні. */
        fun cleanUp(folder: File) {
            folder.listFiles { file -> PARTIAL.matches(file.name) && System.currentTimeMillis() - file.lastModified() > PARTIAL_KEEP_MS }
                ?.forEach { it.delete() }
        }

        private val PARTIAL = Regex("""\.continuity\d+\.part""")
        private const val PARTIAL_KEEP_MS = 24 * 60 * 60 * 1000L

        fun freeFile(folder: File, name: String): File {
            var file = File(folder, name)
            val stem = name.substringBeforeLast('.', name)
            val extension = name.removePrefix(stem)
            var number = 1
            while (file.exists()) file = File(folder, "$stem (${number++})$extension")
            return file
        }

        /** Щоб галерея та інші застосунки одразу побачили зміну. */
        fun rescan(context: Context, vararg files: File) {
            MediaScannerConnection.scanFile(context, files.map { it.path }.toTypedArray(), null, null)
        }
    }

    /** @return сторінка переліку і скільки всього рядків */
    fun list(path: String, from: Int): Pair<List<PcFileEntry>, Int> {
        val all = if (path.isEmpty()) {
            roots().map { PcFileEntry(name = it.key, label = it.label, dir = true) }
        } else {
            val folder = resolve(path)
            if (!folder.isDirectory) throw PcFileException(PcFileError.NOT_FOUND)
            val files = folder.listFiles() ?: throw PcFileException(PcFileError.DENIED)
            files.filter { !it.name.startsWith(".") }
                .map { file ->
                    val dir = file.isDirectory
                    PcFileEntry(file.name, dir = dir, size = if (dir) 0 else file.length(), time = file.lastModified())
                }
                .sortedWith(compareByDescending<PcFileEntry> { it.dir }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        }
        return all.drop(from.coerceAtLeast(0)).take(PAGE_SIZE) to all.size
    }

    fun resolve(path: String): File {
        val parts = path.split('/')
        val root = roots().find { it.key == parts[0] }?.folder ?: throw PcFileException(PcFileError.DENIED)
        var file = root
        for (part in parts.drop(1)) {
            if (!isPlainName(part)) throw PcFileException(PcFileError.DENIED)
            file = File(file, part)
        }
        val top = root.canonicalPath
        val real = file.canonicalPath
        if (real != top && !real.startsWith("$top/")) throw PcFileException(PcFileError.DENIED)
        return file
    }

    fun folder(path: String): File =
        resolve(path).also { if (!it.isDirectory) throw PcFileException(PcFileError.NOT_FOUND) }

    /** @return справжня назва: якщо така папка вже є, додається номер */
    fun newFolder(path: String, name: String): String {
        if (!isPlainName(name)) throw PcFileException(PcFileError.DENIED)
        val created = freeFile(folder(path), name)
        if (!created.mkdir()) throw PcFileException(PcFileError.FAILED)
        return created.name
    }

    fun rename(path: String, name: String) {
        val file = inside(path)
        val target = File(file.parentFile, name)
        if (!isPlainName(name) || target.exists()) throw PcFileException(PcFileError.DENIED)
        if (!file.renameTo(target)) throw PcFileException(PcFileError.FAILED)
        rescan(context, file, target)
    }

    fun delete(path: String) {
        val file = inside(path)
        val done = file.deleteRecursively()
        rescan(context, file)
        if (!done) throw PcFileException(PcFileError.FAILED)
    }

    /** Саме сховище видаляти чи перейменовувати не можна, лише те, що в ньому. */
    private fun inside(path: String): File {
        if ('/' !in path) throw PcFileException(PcFileError.DENIED)
        return resolve(path).also { if (!it.exists()) throw PcFileException(PcFileError.NOT_FOUND) }
    }
}
