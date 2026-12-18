package com.ecosystem.continuity.ui

import android.Manifest
import android.os.Build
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
import com.ecosystem.continuity.pc.CallMonitor
import com.ecosystem.continuity.pc.PcBridge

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

    LaunchedEffect(Unit) { PcBridge.loadSaved(context) }
    pairingRequest?.let { PcPairingDialog(it.code) }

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

        if (pcName == null) AddPc() else PcActions(isRunning, isReady)
    }
}

@Composable
private fun AddPc() {
    val context = LocalContext.current
    var address by rememberSaveable { mutableStateOf("") }
    // Без дозволу на сповіщення з'єднання теж працює, тому відповідь не перевіряємо
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { PcBridge.pair(context, address) }

    Text("Запустіть Continuity Bridge на комп'ютері, натисніть «Додати телефон» і введіть адресу з його вікна.")
    OutlinedTextField(
        value = address,
        onValueChange = { address = it },
        label = { Text("Адреса комп'ютера, наприклад 192.168.0.10") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Button(
        onClick = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                PcBridge.pair(context, address)
            }
        },
        enabled = address.isNotBlank(),
        modifier = Modifier.fillMaxWidth()
    ) { Text("З'єднати з комп'ютером") }
}

@Composable
private fun PcActions(isRunning: Boolean, isReady: Boolean) {
    val context = LocalContext.current
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) PcBridge.sendFiles(uris) }

    Button(
        onClick = { if (isRunning) PcBridge.disconnect(context) else PcBridge.connect(context) },
        modifier = Modifier.fillMaxWidth()
    ) { Text(if (isRunning) "Відключитися" else "Підключитися") }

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
