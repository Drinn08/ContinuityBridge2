package com.ecosystem.continuity.ui

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ecosystem.continuity.R
import com.ecosystem.continuity.pc.PcBridge
import com.ecosystem.continuity.pc.PcFileEntry
import com.ecosystem.continuity.pc.PcFileError
import com.ecosystem.continuity.pc.PcFileException
import kotlinx.coroutines.CancellationException

/** Папки комп'ютера: відкрити, завантажити, покласти файл. Видаляти на комп'ютері звідси не можна. */
@Composable
fun PcFilesScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val transfer by PcBridge.transfer.collectAsState()
    val busy by PcBridge.downloading.collectAsState()
    val changes by PcBridge.sentFiles.collectAsState()
    var path by rememberSaveable { mutableStateOf("") }
    var entries by remember { mutableStateOf(emptyList<PcFileEntry>()) }
    var message by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<PcFileEntry?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    fun full(entry: PcFileEntry) = if (path.isEmpty()) entry.name else "$path/${entry.name}"
    fun back() = if (path.isEmpty()) onClose() else path = path.substringBeforeLast('/', "")

    BackHandler { back() }
    LaunchedEffect(path, changes, attempt) {
        message = if (entries.isEmpty()) "Відкриваю..." else ""
        try {
            entries = PcBridge.listPc(path)
            message = if (entries.isEmpty()) "Тут порожньо" else ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            entries = emptyList()
            message = explain(e)
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) PcBridge.sendFiles(uris, path) }

    chosen?.let { entry ->
        AlertDialog(
            onDismissRequest = { chosen = null },
            title = { Text(entry.name) },
            text = { Text(Formatter.formatFileSize(context, entry.size)) },
            confirmButton = {
                Button(onClick = {
                    PcBridge.download(context, full(entry), open = true)
                    chosen = null
                }) { Text("Відкрити") }
            },
            dismissButton = {
                TextButton(onClick = {
                    PcBridge.download(context, full(entry), open = false)
                    chosen = null
                }) { Text("Завантажити") }
            }
        )
    }

    Page(
        title = if (path.isEmpty()) "Файли ПК" else path.replace("/", " › "),
        onBack = { back() },
        actions = {
            IconButton(onClick = { attempt++ }) { Icon(Icons.Filled.Refresh, contentDescription = "Оновити") }
        },
        scroll = false
    ) {
        if (path.isNotEmpty()) {
            FilledTonalButton(onClick = { filePicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                Text("Покласти файли в цю папку")
            }
        }
        if (transfer.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text = transfer, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                if (busy) TextButton(onClick = { PcBridge.cancelDownload() }) { Text("Скасувати") }
            }
        }
        if (message.isNotEmpty()) Text(message)
        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
            items(entries) { entry ->
                EntryRow(entry) {
                    if (entry.dir) {
                        path = full(entry)
                        entries = emptyList()
                    } else {
                        chosen = entry
                    }
                }
            }
        }
    }
}

@Composable
private fun EntryRow(entry: PcFileEntry, onClick: () -> Unit) {
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painterResource(if (entry.dir) R.drawable.ic_folder else R.drawable.ic_file),
            contentDescription = null,
            tint = if (entry.dir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = entry.label.ifEmpty { entry.name }, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!entry.dir) {
                val date = if (entry.time == 0L) "" else " · " + DateUtils.formatDateTime(
                    context, entry.time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR
                )
                Text(
                    text = Formatter.formatFileSize(context, entry.size) + date,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

private fun explain(error: Exception): String = when ((error as? PcFileException)?.code) {
    PcFileError.DENIED -> "Комп'ютер не відкриває цю папку телефону. Її можна дозволити в налаштуваннях острівця"
    PcFileError.NOT_FOUND -> "Такої папки вже немає"
    else -> "Не вдалося. Перевірте зв'язок і версію острівця (потрібна 1.3)"
}
