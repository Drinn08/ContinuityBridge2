package com.ecosystem.continuity.launcher

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.ecosystem.continuity.pc.PhoneStorage
import com.ecosystem.continuity.ui.PcFilesScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Рамка панелі режиму столу: заголовок, закриття, однакова форма для Файлів, Віджетів і Швидких налаштувань. */
@Composable
internal fun PanelFrame(title: String, onClose: () -> Unit, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.97f)).padding(20.dp)
            .pointerInput(Unit) { detectTapGestures(onTap = {}) }
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("✕", Modifier.clip(CircleShape).clickable(onClick = onClose).padding(horizontal = 10.dp, vertical = 6.dp), fontSize = 16.sp)
        }
        Spacer(Modifier.height(12.dp))
        content()
    }
}

// ---------- Значки панелі (власні, намальовані) ----------

@Composable
internal fun FolderGlyph(color: Color, modifier: Modifier = Modifier.size(24.dp)) = Canvas(modifier) {
    val w = size.width; val h = size.height
    drawRoundRect(color, Offset(w * 0.08f, h * 0.2f), Size(w * 0.4f, h * 0.2f), CornerRadius(w * 0.06f))
    drawRoundRect(color, Offset(w * 0.08f, h * 0.3f), Size(w * 0.84f, h * 0.52f), CornerRadius(w * 0.1f))
}

@Composable
internal fun WidgetsGlyph(color: Color, modifier: Modifier = Modifier.size(24.dp)) = Canvas(modifier) {
    val s = size.width * 0.38f; val g = size.width * 0.08f; val r = CornerRadius(size.width * 0.1f)
    for (x in 0..1) for (y in 0..1) drawRoundRect(color, Offset(g + x * (s + g), g + y * (s + g)), Size(s, s), r)
}

// ---------- Провідник ----------

private class Place(val label: String, val glyph: String, val dir: File)

private fun openFile(context: Context, f: File) {
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private fun sizeText(b: Long) = when {
    b < 1024 -> "$b Б"; b < 1024 * 1024 -> "${b / 1024} КБ"; b < 1024L * 1024 * 1024 -> "${b / 1024 / 1024} МБ"; else -> "%.1f ГБ".format(b / 1024.0 / 1024 / 1024)
}

/** Власний провідник: пам'ять планшета, відомі теки й «Файли ПК» з Continuity Bridge. */
@Composable
internal fun FilesPanel(onClose: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val root = remember { Environment.getExternalStorageDirectory() }
    val places = remember {
        fun pub(n: String) = Environment.getExternalStoragePublicDirectory(n)
        listOf(
            Place("Внутрішня пам'ять", "💾", root), Place("Завантаження", "⬇️", pub(Environment.DIRECTORY_DOWNLOADS)),
            Place("Фото", "🖼️", pub(Environment.DIRECTORY_DCIM)), Place("Знімки екрана", "📷", pub(Environment.DIRECTORY_PICTURES)),
            Place("Документи", "📄", pub(Environment.DIRECTORY_DOCUMENTS)), Place("Музика", "🎵", pub(Environment.DIRECTORY_MUSIC)),
        )
    }
    var pc by remember { mutableStateOf(false) }
    var dir by remember { mutableStateOf(root) }
    var tick by remember { mutableStateOf(0) }
    val allowed = remember(tick) { PhoneStorage.isAllowed() }
    var entries by remember { mutableStateOf<List<File>>(emptyList()) }
    LaunchedEffect(dir, tick) {
        entries = withContext(Dispatchers.IO) {
            runCatching { dir.listFiles()?.filter { !it.name.startsWith(".") }?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) }.getOrNull().orEmpty()
        }
    }
    val maxH = (LocalConfiguration.current.screenHeightDp - 150).coerceIn(300, 540)
    PanelFrame("Файли", onClose, modifier.width(820.dp).height(maxH.dp)) {
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(190.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                places.forEach { p ->
                    val on = !pc && dir == p.dir
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else Color.Transparent)
                            .clickable { pc = false; dir = p.dir }.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) { FolderGlyph(MaterialTheme.colorScheme.primary, Modifier.size(20.dp)); Text(p.label, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (pc) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else Color.Transparent)
                        .clickable { pc = true }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) { Text("ПК", Modifier.width(20.dp), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary); Text("Файли ПК", fontSize = 14.sp) }
            }
            Spacer(Modifier.width(12.dp))
            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(16.dp))) {
                if (pc) PcFilesScreen(onClose = { pc = false })
                else Column(Modifier.fillMaxSize()) {
                    if (!allowed) Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("Потрібен доступ до всіх файлів", Modifier.weight(1f), fontSize = 13.sp)
                        Text("Дозволити", Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary).clickable {
                            runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        }.padding(horizontal = 14.dp, vertical = 8.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onPrimary)
                        Text("Оновити", Modifier.clip(RoundedCornerShape(50)).clickable { tick++ }.padding(8.dp), fontSize = 13.sp)
                    }
                    // Шлях: на теку вище одним дотиком
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (dir != root && dir.parentFile != null) Text("‹ Назад", Modifier.clip(RoundedCornerShape(50)).clickable { dir.parentFile?.let { dir = it } }.padding(horizontal = 10.dp, vertical = 6.dp),
                            fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                        Text(dir.absolutePath.removePrefix(root.absolutePath).ifEmpty { "/" }, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (entries.isEmpty()) Text(if (allowed) "Тут порожньо" else "Без доступу тека може здатися порожньою", Modifier.padding(16.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(entries, key = { it.absolutePath }) { f ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).hoverBg().clickable { if (f.isDirectory) dir = f else openFile(context, f) }.padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (f.isDirectory) FolderGlyph(MaterialTheme.colorScheme.primary, Modifier.size(24.dp))
                                else Box(Modifier.size(24.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                                    Text(f.extension.take(3).uppercase().ifEmpty { "·" }, fontSize = 8.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                }
                                Text(f.name, Modifier.weight(1f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(if (f.isDirectory) "" else sizeText(f.length()), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(DateFormat.getDateInstance(DateFormat.SHORT).format(Date(f.lastModified())), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------- Віджети ----------

/** Панель віджетів (Win+W): ті самі віджети, що й на головному екрані, і кнопка додавання. */
@Composable
internal fun WidgetsPanel(hub: WidgetHub, home: HomeModel, onAdd: () -> Unit, onClose: () -> Unit, modifier: Modifier) {
    PanelFrame("Віджети", onClose, modifier.width(460.dp)) {
        Box(Modifier.weight(1f, fill = false)) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(home.widgets.toList(), key = { it }) { id -> WidgetCell(hub, id, onGone = { hub.delete(id); home.removeWidget(id) }) }
                item {
                    if (home.widgets.isEmpty()) Text("Віджетів ще немає. Додай годинник, погоду чи календар.", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Text("+ Додати віджет", Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary).clickable(onClick = onAdd).padding(horizontal = 20.dp, vertical = 12.dp),
                        fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onPrimary)
                }
            }
        }
    }
}

// ---------- Швидкі налаштування ----------

private fun netText(c: Context): String {
    val cm = c.getSystemService(ConnectivityManager::class.java)
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "Немає мережі"
    return when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Мобільна мережа"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Дріт"
        else -> "Мережа є"
    }
}

/** Куток системної області: гучність, мережа, швидкі кнопки системних панелей і шторка сповіщень. */
@Composable
internal fun QuickPanel(battery: Int, onShade: () -> Unit, onClose: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val audio = remember { context.getSystemService(AudioManager::class.java) }
    val max = remember { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var vol by remember { mutableStateOf(audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()) }
    val net = remember { netText(context) }
    fun panel(action: String) = runCatching { context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    PanelFrame("Швидкі налаштування", onClose, modifier.width(380.dp)) {
        Text("Гучність", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(vol, { vol = it; audio.setStreamVolume(AudioManager.STREAM_MUSIC, it.toInt(), 0) }, valueRange = 0f..max.toFloat(), steps = max - 1)
        Text("$net · Заряд ${if (battery >= 0) "$battery%" else "—"}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        @Composable fun Pill(label: String, onClick: () -> Unit) = Text(label, Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)).clickable(onClick = onClick).padding(14.dp), fontSize = 14.sp)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Сповіщення") { onClose(); onShade() }
            if (Build.VERSION.SDK_INT >= 29) {
                Pill("Wi-Fi та інтернет") { panel(Settings.Panel.ACTION_INTERNET_CONNECTIVITY) }
                Pill("Гучність і звук") { panel(Settings.Panel.ACTION_VOLUME) }
            }
            Pill("Bluetooth") { panel(Settings.ACTION_BLUETOOTH_SETTINGS) }
            Pill("Налаштування CatPix") { onClose(); LauncherSettings.show = true }
            Pill("Налаштування Android") { panel(Settings.ACTION_SETTINGS) }
        }
    }
}

// ---------- Віджети прямо на столі ----------

/**
 * Справжній віджет Android на робочому столі. Тягнеться за смужку зверху, розмір міняється кутом, × прибирає.
 * Розташування (dp) лежить у layout: x, y, ширина, висота.
 */
@Composable
internal fun DeskWidget(hub: WidgetHub, id: Int, box: List<Float>, onChange: (List<Float>, Boolean) -> Unit, onGone: () -> Unit) {
    val context = LocalContext.current
    val info = remember(id) { hub.info(id) }
    if (info == null) { LaunchedEffect(id) { onGone() }; return }
    val density = context.resources.displayMetrics.density
    val cur by rememberUpdatedState(box)
    val (x, y, w, h) = box
    // Розмір віджету система отримує лише коли рух стих: інакше він перемальовується на кожен кадр
    var applied by remember { mutableStateOf(w to h) }
    LaunchedEffect(w, h) { kotlinx.coroutines.delay(250); applied = w to h }
    Box(
        Modifier.offset { androidx.compose.ui.unit.IntOffset((x * density).toInt(), (y * density).toInt()) }
            .size(w.dp, h.dp).clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.35f))
    ) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { c -> runCatching { hub.host.createView(c, id, info) }.getOrElse { android.view.View(c) } },
            update = { v ->
                (v as? android.appwidget.AppWidgetHostView)?.updateAppWidgetSize(android.os.Bundle(), applied.first.toInt(), applied.second.toInt(), applied.first.toInt(), applied.second.toInt())
            },
            modifier = Modifier.fillMaxSize()
        )
        // Смужка перетягування
        Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().height(20.dp).pointerInput(id) {
                detectDragGestures(
                    onDragEnd = { onChange(cur, true) }, onDragCancel = { onChange(cur, true) }
                ) { change, drag ->
                    change.consume()
                    val b = cur
                    onChange(listOf(b[0] + drag.x / density, b[1] + drag.y / density, b[2], b[3]), false)
                }
            },
            contentAlignment = Alignment.TopCenter
        ) { Box(Modifier.padding(top = 6.dp).size(width = 44.dp, height = 5.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f))) }
        Text("×", Modifier.align(Alignment.TopEnd).padding(6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.4f))
            .clickable(onClick = onGone).padding(horizontal = 9.dp, vertical = 1.dp), fontSize = 15.sp, color = Color.White)
        // Кут зміни розміру
        Box(
            Modifier.align(Alignment.BottomEnd).size(36.dp).pointerInput(id) {
                detectDragGestures(
                    onDragEnd = { onChange(cur, true) }, onDragCancel = { onChange(cur, true) }
                ) { change, drag ->
                    change.consume()
                    val b = cur
                    onChange(listOf(b[0], b[1], (b[2] + drag.x / density).coerceIn(120f, 900f), (b[3] + drag.y / density).coerceIn(90f, 700f)), false)
                }
            },
            contentAlignment = Alignment.BottomEnd
        ) { Text("◢", Modifier.padding(end = 6.dp, bottom = 2.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)) }
    }
}
