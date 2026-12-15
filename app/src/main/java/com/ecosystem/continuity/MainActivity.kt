package com.ecosystem.continuity

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ecosystem.continuity.core.ConnectionForegroundService
import com.ecosystem.continuity.core.EcosystemPacket

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ContinuitySetupScreen()
                }
            }
        }
    }

    @SuppressLint("BatteryLife")
    @Composable
    fun ContinuitySetupScreen() {
        val status by ConnectionForegroundService.connectionStatus.collectAsState()
        val lastMessage by ConnectionForegroundService.lastReceivedMessage.collectAsState()
        val notifications by ConnectionForegroundService.receivedNotifications.collectAsState()

        val pairing by ConnectionForegroundService.pairingRequest.collectAsState()
        val isRunning by ConnectionForegroundService.isRunning.collectAsState()

        pairing?.let { request ->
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
                    Button(onClick = { ConnectionForegroundService.confirmPairing() }) {
                        Text("Код збігається")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { ConnectionForegroundService.rejectPairing() }) {
                        Text("Відхилити")
                    }
                }
            )
        }

        val permissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) {
            val serviceIntent = Intent(this, ConnectionForegroundService::class.java)
            startForegroundService(serviceIntent)
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(text = "Continuity Bridge • Етап 2", style = MaterialTheme.typography.headlineSmall)
            Text(text = "Пристрій: ${Build.MANUFACTURER} ${Build.MODEL}")
            
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(text = "Статус: $status", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(text = "Останній пакет: $lastMessage", style = MaterialTheme.typography.bodySmall)
                }
            }

            Button(
                onClick = {
                    val perms = mutableListOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        perms.add(Manifest.permission.BLUETOOTH_SCAN)
                        perms.add(Manifest.permission.BLUETOOTH_ADVERTISE)
                        perms.add(Manifest.permission.BLUETOOTH_CONNECT)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
                        perms.add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    permissionLauncher.launch(perms.toTypedArray())
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("1. Дозволи та запуск мосту")
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val pm = getSystemService(PowerManager::class.java)
                        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:$packageName")
                            }
                            startActivity(intent)
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("2. Батарея")
                }

                OutlinedButton(
                    onClick = {
                        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("3. Доступ до пушів")
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        ConnectionForegroundService.sendPacket(
                            EcosystemPacket(
                                type = "PING",
                                senderDevice = Build.MODEL,
                                body = "Тестовий сигнал працює!"
                            )
                        )
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Тест Ping")
                }

                Button(
                    onClick = {
                        val clipboard = getSystemService(ClipboardManager::class.java)
                        val text = clipboard.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
                        if (text.isNotBlank()) {
                            ConnectionForegroundService.sendPacket(
                                EcosystemPacket(
                                    type = "CLIPBOARD",
                                    senderDevice = Build.MODEL,
                                    body = text
                                )
                            )
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Надіслати буфер")
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { ConnectionForegroundService.startPairing() },
                    enabled = isRunning,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Додати пристрій")
                }

                OutlinedButton(
                    onClick = { ConnectionForegroundService.forgetDevices() },
                    enabled = isRunning,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Забути пристрої")
                }
            }

            Divider(modifier = Modifier.padding(vertical = 4.dp))
            Text(text = "Сповіщення з іншого пристрою:", style = MaterialTheme.typography.titleSmall)

            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(notifications) { notif ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(text = "[${notif.senderDevice}] ${notif.title}", style = MaterialTheme.typography.labelLarge)
                            Text(text = notif.body, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}