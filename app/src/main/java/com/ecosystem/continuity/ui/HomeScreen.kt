package com.ecosystem.continuity.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings as SettingsIcon
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ecosystem.continuity.R
import com.ecosystem.continuity.pc.FoundPc
import com.ecosystem.continuity.pc.PcBridge
import com.ecosystem.continuity.pc.PcDiscovery
import com.ecosystem.continuity.pc.PcProblem
import com.ecosystem.continuity.pc.Tailscale
import com.ecosystem.continuity.update.AppUpdate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Хвилина: за цей час треба встигнути натиснути «Додати» на комп'ютері. */
private const val SEARCH_ATTEMPTS = 40
private const val SEARCH_STEP_MS = 1_500L
private val PROGRESS = Regex(" — (\\d+)%$")

/** Головна: стан комп'ютера, одна велика кнопка і плитки дій. */
@Composable
fun HomeScreen(onFiles: () -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val pcName by PcBridge.pcName.collectAsState()
    val isReady by PcBridge.isReady.collectAsState()
    val update by AppUpdate.available.collectAsState()

    Page(
        title = "Continuity Bridge",
        actions = {
            IconButton(onClick = onSettings) {
                BadgedBox(badge = { if (update != null) androidx.compose.material3.Badge() }) {
                    Icon(Icons.Filled.SettingsIcon, contentDescription = "Налаштування")
                }
            }
        }
    ) {
        UpdateBanner()
        StatusCard()
        if (pcName == null) {
            AddPc()
        } else {
            PermissionBanner(onSettings)
            Actions(context, isReady, onFiles)
            ClipboardBanner()
        }
    }
}

@Composable
private fun StatusCard() {
    val context = LocalContext.current
    val status by PcBridge.status.collectAsState()
    val transfer by PcBridge.transfer.collectAsState()
    val pcName by PcBridge.pcName.collectAsState()
    val isRunning by PcBridge.isRunning.collectAsState()
    val isReady by PcBridge.isReady.collectAsState()
    val route by PcBridge.route.collectAsState()
    val problem by PcBridge.problem.collectAsState()
    val colors = MaterialTheme.colorScheme

    // Коли зв'язок з'являється, картка заливається зеленим, а значок пружно підскакує
    val glass by animateColorAsState(if (isReady) colors.primaryContainer else colors.surfaceContainer, tween(500), label = "status")
    val pop by animateFloatAsState(if (isReady) 1f else 0.92f, spring(dampingRatio = 0.35f, stiffness = 300f), label = "pop")
    val shape = RoundedCornerShape(32.dp)
    Card(
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = glass, contentColor = colors.onSurface),
        modifier = Modifier.fillMaxWidth().glassEdge(shape)
    ) {
        Column(
            modifier = Modifier.padding(24.dp).animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.graphicsLayer { scaleX = pop; scaleY = pop }) { Badge(
                    R.drawable.ic_computer, if (isReady) Tint.Green else colors.surfaceContainerHighest,
                    if (isReady) Tint.Ink else colors.onSurface, size = 56
                ) }
                Column {
                    Text(pcName ?: "Комп'ютер ще не додано", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = when {
                            isReady -> "На зв'язку · $route"
                            problem != null -> "Немає зв'язку"
                            else -> status
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant
                    )
                }
            }
            if (transfer.isNotEmpty()) {
                Text(transfer, style = MaterialTheme.typography.bodyMedium)
                PROGRESS.find(transfer)?.let { match ->
                    WavyProgress(match.groupValues[1].toInt() / 100f, if (isReady) Tint.Green else colors.primary)
                }
            }
            if (!isReady) problem?.let { ProblemHelp(it) }
            if (pcName != null) {
                val modifier = Modifier.fillMaxWidth().height(56.dp)
                if (isRunning) {
                    OutlinedButton(onClick = { PcBridge.disconnect(context) }, modifier = modifier) {
                        Text("Відключити", style = MaterialTheme.typography.titleMedium)
                    }
                } else {
                    Button(onClick = { PcBridge.connect(context) }, modifier = modifier) {
                        Text("Підключити", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}

/** Причина простими словами і одна кнопка, яка її виправляє. */
@Composable
private fun ProblemHelp(problem: PcProblem) {
    val context = LocalContext.current
    val text: String
    val button: String
    val fix: () -> Unit
    when (problem) {
        PcProblem.NO_NETWORK -> {
            text = "Телефон без мережі. Увімкніть Wi-Fi або мобільний інтернет."
            button = "Відкрити Wi-Fi"
            fix = { context.startActivity(Intent(Settings.Panel.ACTION_WIFI)) }
        }
        PcProblem.TAILSCALE_OFF -> {
            text = "Поруч комп'ютера немає, а Tailscale вимкнено. Якщо ви не вдома, увімкніть його."
            button = "Увімкнути Tailscale"
            fix = { Tailscale.openIntent(context)?.let(context::startActivity) }
        }
        PcProblem.NOT_FOUND -> {
            text = "Комп'ютер не відповідає. Перевірте, що він увімкнений, а в острівці підключено телефон."
            button = "Спробувати зараз"
            fix = { PcBridge.retry() }
        }
        PcProblem.NOT_PAIRED -> {
            text = "Комп'ютер більше не знає цей телефон. Його треба додати ще раз."
            button = "Додати знову"
            fix = { PcBridge.forget(context) }
        }
    }
    Text(text, style = MaterialTheme.typography.bodyMedium)
    FilledTonalButton(onClick = fix, modifier = Modifier.fillMaxWidth()) { Text(button) }
}

@Composable
private fun Actions(context: Context, isReady: Boolean, onFiles: () -> Unit) {
    val sharedFolder by PcBridge.sharedFolder.collectAsState()
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) PcBridge.sendFiles(uris) }

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ActionTile("Файли ПК", R.drawable.ic_folder, Tint.Blue, isReady, Modifier.weight(1f).appear(1), onFiles)
        ActionTile("Надіслати файл", R.drawable.ic_upload, Tint.Amber, isReady, Modifier.weight(1f).appear(2)) {
            filePicker.launch(arrayOf("*/*"))
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ActionTile("Надіслати буфер", R.drawable.ic_clipboard, Tint.Violet, isReady, Modifier.weight(1f).appear(3)) {
            val text = context.clipboardText()
            if (text.isNotBlank()) PcBridge.sendClipboard(text)
            else context.startActivity(Intent(context, com.ecosystem.continuity.pc.ClipSendActivity::class.java))   // можливо, там картинка
        }
        ActionTile("Заблокувати", R.drawable.ic_lock, Tint.Red, isReady, Modifier.weight(1f).appear(4)) { PcBridge.lockPc() }
    }
    // Працює і без зв'язку з комп'ютером: папка лежить на Google Диску
    if (sharedFolder.isNotEmpty()) {
        ActionTile("Спільна папка", R.drawable.ic_cloud, Tint.Green, enabled = true, modifier = Modifier.fillMaxWidth().appear(5)) {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(sharedFolder)))
        }
    }
    // Лише на планшеті: лаунчер CatPix можна відкрити для проби, не роблячи його головним екраном
    if (context.resources.configuration.smallestScreenWidthDp >= 600) {
        ActionTile("Відкрити CatPix", R.drawable.ic_computer, Tint.Blue, enabled = true, modifier = Modifier.fillMaxWidth().appear(6)) {
            context.startActivity(Intent(context, com.ecosystem.continuity.launcher.LauncherActivity::class.java))
        }
    }
}

/** Одна підказка замість кількох кнопок. «Пізніше» ховає її назовсім: дозволи завжди є в налаштуваннях. */
@Composable
private fun PermissionBanner(onSettings: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { context.getSharedPreferences("ui", Context.MODE_PRIVATE) }
    var hidden by remember { mutableStateOf(settings.getBoolean("permissions_later", false)) }
    val missing by rememberOnResume { PcPermission.missing(it) }
    if (hidden || missing.isEmpty()) return

    Banner("Лишилося дати дозволи", "Щоб комп'ютер показував: " + missing.joinToString { it.short } + ".") {
        TextButton(onClick = {
            settings.edit().putBoolean("permissions_later", true).apply()
            hidden = true
        }) { Text("Пізніше") }
        Button(onClick = onSettings) { Text("Налаштувати") }
    }
}

@Composable
private fun UpdateBanner() {
    val context = LocalContext.current
    val update by AppUpdate.available.collectAsState()
    val status by AppUpdate.status.collectAsState()
    val busy by AppUpdate.busy.collectAsState()
    val info = update ?: return

    Banner("Доступна версія ${info.versionName}", status) {
        Button(onClick = { AppUpdate.install(context) }, enabled = !busy) { Text("Оновити") }
    }
}

@Composable
private fun Banner(title: String, text: String, buttons: @Composable RowScope.() -> Unit) {
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer
        ),
        modifier = Modifier.fillMaxWidth().glassEdge(CardShape)
    ) {
        Column(modifier = Modifier.padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.bodyMedium)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                content = buttons
            )
        }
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
                result = withContext(Dispatchers.IO) { PcDiscovery.find("", SEARCH_STEP_MS, google = PcBridge.googleToken != null) }
                if (result.isNotEmpty()) break
            }
            searching = false
            found = result
            if (result.isEmpty()) {
                hint = "Комп'ютер не знайдено. Перевірте, що в острівці підключено телефон " +
                    "і що обидва пристрої в одній домашній мережі, не гостьовій."
            }
            // Єдиний комп'ютер вибирати зі списку зайве: користувач однаково звіряє код
            result.singleOrNull()?.let { PcBridge.pair(context, it.address) }
        }
    }

    // Без дозволу на сповіщення з'єднання теж працює, тому відповідь не перевіряємо
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { search() }

    Text(
        if (searching) "Погляньте на комп'ютер: острівець запитає, чи додати цей телефон. Натисніть там «Додати телефон»."
        else "Натисніть кнопку, а потім підтвердьте телефон на комп'ютері.",
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.padding(horizontal = 8.dp)
    )
    Button(
        onClick = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                search()
            }
        },
        enabled = !searching,
        modifier = Modifier.fillMaxWidth().height(56.dp)
    ) { Text(if (searching) "Шукаю..." else "Знайти комп'ютер", style = MaterialTheme.typography.titleMedium) }
    if (searching) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

    if (hint.isNotEmpty()) Text(hint, modifier = Modifier.padding(horizontal = 8.dp))
    if (found.size > 1) {
        found.forEach { pc ->
            FilledTonalButton(
                onClick = { PcBridge.pair(context, pc.address) }, modifier = Modifier.fillMaxWidth()
            ) { Text(pc.name) }
        }
    }

    if (manual) {
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text("Адреса, наприклад 192.168.0.10") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        FilledTonalButton(
            onClick = { PcBridge.pair(context, address) },
            enabled = address.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) { Text("З'єднати за адресою") }
    } else {
        TextButton(onClick = { manual = true }) { Text("Ввести адресу вручну") }
    }
}

@Composable
fun PcPairingDialog(code: String) {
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

/** Без дозволу на читання журналу буфер телефона їде на ПК лише при відкритому застосунку: кажемо про це. */
@Composable
private fun ClipboardBanner() {
    val off by rememberOnResume { !com.ecosystem.continuity.pc.ClipWatcher.allowed(it) }
    if (!off) return
    Banner(
        "Буфер у фоні вимкнено",
        "Після оновлення Android скинув дозвіл. Буфер телефона їде на ПК, лише поки застосунок відкритий. Щоб повернути: підключи телефон кабелем чи по Wi-Fi до ПК і запусти tools\\enable-background-clipboard.ps1."
    ) {}
}
