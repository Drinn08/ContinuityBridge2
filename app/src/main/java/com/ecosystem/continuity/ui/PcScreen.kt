package com.ecosystem.continuity.ui

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.ecosystem.continuity.R
import com.ecosystem.continuity.pc.CallMonitor
import com.ecosystem.continuity.pc.FoundPc
import com.ecosystem.continuity.pc.PcBridge
import com.ecosystem.continuity.pc.PcDiscovery
import com.ecosystem.continuity.pc.PcTileService
import com.ecosystem.continuity.pc.PhoneStorage
import com.ecosystem.continuity.pc.Tailscale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SEARCH_ATTEMPTS = 6
private const val SEARCH_STEP_MS = 1_500L

/** Зв'язок з програмою на комп'ютері. */
@Composable
fun PcScreen() {
    val context = LocalContext.current
    val status by PcBridge.status.collectAsState()
    val transfer by PcBridge.transfer.collectAsState()
    val pcName by PcBridge.pcName.collectAsState()
    val isRunning by PcBridge.isRunning.collectAsState()
    val isReady by PcBridge.isReady.collectAsState()
    val pairingRequest by PcBridge.pairingRequest.collectAsState()

    var showFiles by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) { PcBridge.loadSaved(context) }
    pairingRequest?.let { PcPairingDialog(it.code) }
    if (showFiles && isReady) {
        PcFilesScreen(onClose = { showFiles = false })
        return
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(text = pcName ?: "Комп'ютер ще не додано", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(4.dp))
                Text(text = status, style = MaterialTheme.typography.bodyMedium)
                if (transfer.isNotEmpty()) Text(text = transfer, style = MaterialTheme.typography.bodySmall)
            }
        }

        if (pcName == null) AddPc() else PcActions(isRunning, isReady, onFiles = { showFiles = true })
    }
}

/** Телефон сам знаходить комп'ютер у домашній мережі. Адреса вручну лишається про запас. */
@Composable
private fun AddPc() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var address by rememberSaveable { mutableStateOf("") }
    var manual by rememberSaveable { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf(emptyList<FoundPc>()) }
    var hint by remember { mutableStateOf("") }

    fun search() {
        if (searching) return
        searching = true
        hint = ""
        scope.launch {
            var result = emptyList<FoundPc>()
            for (attempt in 1..SEARCH_ATTEMPTS) {
                result = withContext(Dispatchers.IO) { PcDiscovery.find("", SEARCH_STEP_MS) }
                if (result.isNotEmpty()) break
            }
            searching = false
            found = result
            if (result.isEmpty()) {
                hint = "Комп'ютер не знайдено. Перевірте, що на ньому натиснуто «Додати телефон» " +
                    "і що обидва пристрої в одній мережі."
            }
            // Єдиний комп'ютер вибирати зі списку зайве: користувач однаково звіряє код
            result.singleOrNull()?.let { PcBridge.pair(context, it.address) }
        }
    }

    // Без дозволу на сповіщення з'єднання теж працює, тому відповідь не перевіряємо
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { search() }

    Text("На комп'ютері натисніть «Додати телефон», потім тут «Знайти комп'ютер».")
    Button(
        onClick = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                search()
            }
        },
        enabled = !searching,
        modifier = Modifier.fillMaxWidth()
    ) { Text(if (searching) "Шукаю..." else "Знайти комп'ютер") }

    if (hint.isNotEmpty()) Text(text = hint, style = MaterialTheme.typography.bodyMedium)
    if (found.size > 1) {
        found.forEach { pc ->
            OutlinedButton(
                onClick = { PcBridge.pair(context, pc.address) },
                modifier = Modifier.fillMaxWidth()
            ) { Text(pc.name) }
        }
    }

    if (manual) {
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text("Адреса з комп'ютера, наприклад 192.168.0.10") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedButton(
            onClick = { PcBridge.pair(context, address) },
            enabled = address.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) { Text("З'єднати за адресою") }
    } else {
        TextButton(onClick = { manual = true }) { Text("Ввести адресу вручну") }
    }
}

/** Пропонує додати плитку в шторку. До Android 13 її можна перетягнути туди лише вручну. */
@Composable
private fun AddTileButton() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    OutlinedButton(
        onClick = {
            context.getSystemService(StatusBarManager::class.java).requestAddTileService(
                ComponentName(context, PcTileService::class.java),
                "Комп'ютер",
                Icon.createWithResource(context, R.drawable.ic_link),
                context.mainExecutor
            ) { result ->
                if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                    PcBridge.transfer.value = "Кнопка вже є у шторці"
                }
            }
        },
        modifier = Modifier.fillMaxWidth()
    ) { Text("Додати кнопку в шторку") }
}

/** Спільна папка на Google Диску: відкриває її в застосунку «Диск», працює і без зв'язку з комп'ютером. */
@Composable
private fun SharedFolderButton() {
    val context = LocalContext.current
    val link by PcBridge.sharedFolder.collectAsState()
    if (link.isEmpty()) return
    Button(
        onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) },
        modifier = Modifier.fillMaxWidth()
    ) { Text("Спільна папка на Диску") }
}

/** Без цього дозволу комп'ютер не бачить файлів телефону. Решта працює і так. */
@Composable
private fun AllFilesButton() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(PhoneStorage.isAllowed()) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        allowed = PhoneStorage.isAllowed()
    }
    if (allowed) return
    OutlinedButton(
        onClick = {
            settings.launch(
                Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
            )
        },
        modifier = Modifier.fillMaxWidth()
    ) { Text("Доступ до всіх файлів") }
    Text(
        text = "Потрібен, щоб відкривати файли телефону на комп'ютері. Бачить їх лише ваш доданий комп'ютер.",
        style = MaterialTheme.typography.bodySmall
    )
}

/** Показується, лише коли Tailscale не вдалося ввімкнути без користувача. */
@Composable
private fun TailscaleButton() {
    val context = LocalContext.current
    val needed by PcBridge.needsTailscale.collectAsState()
    if (!needed) return
    Button(
        onClick = { Tailscale.openIntent(context)?.let(context::startActivity) },
        modifier = Modifier.fillMaxWidth()
    ) { Text("Увімкнути Tailscale") }
}

@Composable
private fun PcActions(isRunning: Boolean, isReady: Boolean, onFiles: () -> Unit) {
    val context = LocalContext.current
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) PcBridge.sendFiles(uris) }

    Button(
        onClick = { if (isRunning) PcBridge.disconnect(context) else PcBridge.connect(context) },
        modifier = Modifier.fillMaxWidth()
    ) { Text(if (isRunning) "Відключити" else "Підключити") }

    TailscaleButton()

    Button(
        onClick = onFiles,
        enabled = isReady,
        modifier = Modifier.fillMaxWidth()
    ) { Text("Файли ПК") }
    SharedFolderButton()

    Button(
        onClick = { filePicker.launch(arrayOf("*/*")) },
        enabled = isReady,
        modifier = Modifier.fillMaxWidth()
    ) { Text("Надіслати файли") }

    Button(
        onClick = {
            val text = context.clipboardText()
            if (text.isNotBlank()) PcBridge.sendClipboard(text)
        },
        enabled = isReady,
        modifier = Modifier.fillMaxWidth()
    ) { Text("Надіслати буфер") }

    Button(
        onClick = { PcBridge.lockPc() },
        enabled = isReady,
        modifier = Modifier.fillMaxWidth()
    ) { Text("Заблокувати комп'ютер") }

    ForwardingButtons()
    AllFilesButton()
    AddTileButton()

    OutlinedButton(
        onClick = { PcBridge.forget(context) },
        modifier = Modifier.fillMaxWidth()
    ) { Text("Забути комп'ютер") }
}

/** Дозволи, без яких дзвінки та сповіщення не потраплять на комп'ютер. */
@Composable
private fun ForwardingButtons() {
    val context = LocalContext.current
    var callsAllowed by remember { mutableStateOf(CallMonitor.hasPermissions(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        callsAllowed = CallMonitor.hasPermissions(context)
        if (!callsAllowed) PcBridge.transfer.value = "Дозвольте дзвінки й контакти в налаштуваннях застосунку"
    }

    if (!callsAllowed) {
        OutlinedButton(
            onClick = { permissionLauncher.launch(CallMonitor.PERMISSIONS) },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Показувати дзвінки на комп'ютері") }
    }
    OutlinedButton(
        onClick = { context.openNotificationAccessSettings() },
        modifier = Modifier.fillMaxWidth()
    ) { Text("Доступ до сповіщень") }
}

@Composable
private fun PcPairingDialog(code: String) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Додати комп'ютер?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = code, style = MaterialTheme.typography.displayMedium)
                Text("Підтверджуйте, лише якщо на комп'ютері такий самий код.")
            }
        },
        confirmButton = {
            Button(onClick = { PcBridge.answerPairing(true) }) { Text("Код збігається") }
        },
        dismissButton = {
            TextButton(onClick = { PcBridge.answerPairing(false) }) { Text("Відхилити") }
        }
    )
}
