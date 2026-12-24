package com.ecosystem.continuity.ui

import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.ecosystem.continuity.core.Bridge
import com.ecosystem.continuity.core.ConnectionForegroundService
import com.ecosystem.continuity.core.EcosystemPacket
import com.ecosystem.continuity.core.PacketType
import com.ecosystem.continuity.core.PairingRequest

/** Зв'язок з іншим телефоном чи планшетом. */
@Composable
fun PhoneScreen(onBack: () -> Unit) {
    val status by Bridge.status.collectAsState()
    val isRunning by Bridge.isRunning.collectAsState()
    val lastMessage by Bridge.lastMessage.collectAsState()
    val notifications by Bridge.notifications.collectAsState()
    val pairingRequest by Bridge.pairingRequest.collectAsState()

    pairingRequest?.let { PairingDialog(it) }

    Page(title = "Інший телефон", onBack = onBack, scroll = false) {
        Text(text = "Пристрій: ${Build.MANUFACTURER} ${Build.MODEL}")

        StatusCard(status, lastMessage)
        SetupButtons()
        SendButtons()
        DeviceButtons(enabled = isRunning)

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        Text(text = "Сповіщення з іншого пристрою:", style = MaterialTheme.typography.titleSmall)
        NotificationList(notifications, modifier = Modifier.fillMaxWidth().weight(1f))
    }
}

@Composable
private fun PairingDialog(request: PairingRequest) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text("З'єднати з ${request.deviceName}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = request.code, style = MaterialTheme.typography.displayMedium)
                Text("Підтверджуйте, лише якщо на іншому пристрої такий самий код.")
            }
        },
        confirmButton = {
            Button(onClick = { Bridge.confirmPairing() }) { Text("Код збігається") }
        },
        dismissButton = {
            TextButton(onClick = { Bridge.rejectPairing() }) { Text("Відхилити") }
        }
    )
}

@Composable
private fun StatusCard(status: String, lastMessage: String) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(text = "Статус: $status", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = "Останній пакет: $lastMessage", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SetupButtons() {
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { context.startBridge() }

    Button(
        onClick = { permissionLauncher.launch(requiredPermissions()) },
        modifier = Modifier.fillMaxWidth()
    ) { Text("1. Дозволи та запуск мосту") }

    ButtonRow {
        OutlinedButton(
            onClick = { context.requestIgnoreBatteryOptimizations() },
            modifier = Modifier.weight(1f)
        ) { Text("2. Батарея") }

        OutlinedButton(
            onClick = { context.openNotificationAccessSettings() },
            modifier = Modifier.weight(1f)
        ) { Text("3. Доступ до пушів") }
    }
}

@Composable
private fun SendButtons() {
    val context = LocalContext.current
    ButtonRow {
        Button(
            onClick = { Bridge.send(PacketType.PING, "Тестовий сигнал працює!") },
            modifier = Modifier.weight(1f)
        ) { Text("Тест Ping") }

        Button(
            onClick = {
                val text = context.clipboardText()
                if (text.isNotBlank()) Bridge.send(PacketType.CLIPBOARD, text)
            },
            modifier = Modifier.weight(1f)
        ) { Text("Надіслати буфер") }
    }
}

@Composable
private fun DeviceButtons(enabled: Boolean) {
    ButtonRow {
        OutlinedButton(
            onClick = { Bridge.startPairing() },
            enabled = enabled,
            modifier = Modifier.weight(1f)
        ) { Text("Додати пристрій") }

        OutlinedButton(
            onClick = { Bridge.forgetDevices() },
            enabled = enabled,
            modifier = Modifier.weight(1f)
        ) { Text("Забути пристрої") }
    }
    if (enabled) {
        val context = LocalContext.current
        // Без кнопки пошук поруч тривав би до перезавантаження і їв батарею
        OutlinedButton(
            onClick = { context.stopService(Intent(context, ConnectionForegroundService::class.java)) },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Вимкнути міст") }
    }
}

@Composable
private fun ButtonRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

@Composable
private fun NotificationList(notifications: List<EcosystemPacket>, modifier: Modifier) {
    LazyColumn(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(notifications) { notification ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = "[${notification.senderDevice}] ${notification.title}",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(text = notification.body, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
