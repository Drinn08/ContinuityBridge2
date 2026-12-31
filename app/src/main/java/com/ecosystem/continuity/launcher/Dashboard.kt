package com.ecosystem.continuity.launcher

import android.Manifest
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.lifecycle.repeatOnLifecycle
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Подія календаря планшета: назва, початок, місце (аудиторія). */
internal data class CalEvent(val title: String, val begin: Long, val end: Long, val place: String)

/**
 * Дашборд планшета: великий легкий годинник, дата і найближчі події з календаря ПЛАНШЕТА
 * (`CalendarContract`, дозвіл READ_CALENDAR). Дані лишаються на планшеті, нікуди не надсилаються.
 * Без дозволу картка пропонує його дати й не падає.
 */
@Composable
internal fun Dashboard() {
    val context = LocalContext.current
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { CardPrefs.load(context) }
    WhileStarted { while (true) { now = System.currentTimeMillis(); delay(60_000 - now % 60_000) } }   // зміна хвилини, лише поки екран на виду
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    var events by remember { mutableStateOf<List<CalEvent>>(emptyList()) }
    LaunchedEffect(granted, now / 300_000, CardPrefs.on("calendar")) {
        if (granted && CardPrefs.on("calendar")) events = withContext(Dispatchers.IO) { loadEvents(context, now) }
    }

    val time = remember(now) { SimpleDateFormat("HH:mm", UkLocale).format(Date(now)) }
    val date = remember(now) { SimpleDateFormat("EEEE, d MMMM", UkLocale).format(Date(now)) }
    Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(bottom = 8.dp)) {
        if (CardPrefs.on("clock")) Text(time, fontSize = 72.sp, // тінь, щоб читалось на світлих шпалерах
             fontWeight = FontWeight.Light, style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum", shadow = androidx.compose.ui.graphics.Shadow(androidx.compose.ui.graphics.Color(0x99000000), blurRadius = 12f)), maxLines = 1)
        if (CardPrefs.on("clock")) Text(date.replaceFirstChar { it.uppercase() }, fontSize = 16.sp, color = androidx.compose.material3.LocalContentColor.current,
            style = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(androidx.compose.ui.graphics.Color(0x99000000), blurRadius = 12f)))
        Spacer(Modifier.height(16.dp))
        if (CardPrefs.on("ai")) { AiField(); Spacer(Modifier.height(8.dp)) }
        if (CardPrefs.on("project")) { ProjectCard(); Spacer(Modifier.height(8.dp)) }
        PinnedRow()
        if (PinStore.pins.isNotEmpty()) Spacer(Modifier.height(8.dp))
        if (CardPrefs.on("calendar")) Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(glassFill()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!granted) {
                Text("Пари й дедлайни", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text("Дозволь читати календар планшета: події лишаються тут і нікуди не надсилаються.",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { ask.launch(Manifest.permission.READ_CALENDAR) }) { Text("Дозволити календар") }
            } else if (events.isEmpty()) {
                Text("Найближчі 7 днів без подій", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val next = events.first()
                Text("Наступне", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(next.title, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(whenText(next, now), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                events.drop(1).take(3).forEach { e ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(dayTime(e.begin, now), fontSize = 13.sp, style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(e.title, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

private fun whenText(e: CalEvent, now: Long): String {
    val t = SimpleDateFormat("HH:mm", UkLocale)
    val range = if (e.begin <= now && e.end > now) "зараз, до ${t.format(Date(e.end))}" else dayTime(e.begin, now)
    return if (e.place.isBlank()) range else "$range · ${e.place}"
}

private fun dayTime(ms: Long, now: Long): String {
    val day = SimpleDateFormat("yyyyMMdd", UkLocale)
    val time = SimpleDateFormat("HH:mm", UkLocale).format(Date(ms))
    return when {
        day.format(Date(ms)) == day.format(Date(now)) -> time
        day.format(Date(ms)) == day.format(Date(now + 86_400_000)) -> "завтра $time"
        else -> SimpleDateFormat("EE d.MM", UkLocale).format(Date(ms)) + " $time"
    }
}

/** Події наступних 7 днів з календаря планшета, за початком. */
private fun loadEvents(context: android.content.Context, now: Long): List<CalEvent> = runCatching {
    val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
        android.content.ContentUris.appendId(it, now)
        android.content.ContentUris.appendId(it, now + 7 * 86_400_000L)
    }.build()
    val cols = arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
        CalendarContract.Instances.END, CalendarContract.Instances.EVENT_LOCATION)
    val out = ArrayList<CalEvent>()
    context.contentResolver.query(uri, cols, null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
        while (c.moveToNext() && out.size < 8) {
            out += CalEvent(c.getString(0).orEmpty().ifBlank { "Без назви" }, c.getLong(1), c.getLong(2), c.getString(3).orEmpty())
        }
    }
    out.filter { it.end > now }
}.getOrDefault(emptyList())

/**
 * Поле для ШІ: запит іде у встановлений Claude або Gemini (вибір кнопкою збоку), лише після натискання.
 * Жодних ключів і даних календаря чи сповіщень у запит не додаємо.
 */
@Composable
internal fun AiField() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("launcher", android.content.Context.MODE_PRIVATE) }
    var useGemini by remember { mutableStateOf(prefs.getBoolean("ai_gemini", false)) }
    var query by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    val pkg = if (useGemini) "com.google.android.apps.bard" else "com.anthropic.claude"
    fun ask() {
        if (query.isBlank()) return
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
            .putExtra(android.content.Intent.EXTRA_TEXT, query).setPackage(pkg)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        note = runCatching { context.startActivity(send); query = ""; "" }
            .getOrDefault("Не знайшов ${if (useGemini) "Gemini" else "Claude"} на планшеті")
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(glassFill()).padding(start = 20.dp, end = 8.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        androidx.compose.foundation.text.BasicTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { ask() }),
            modifier = Modifier.weight(1f).padding(vertical = 16.dp),
            decorationBox = { inner ->
                if (query.isEmpty()) Text(if (note.isEmpty()) "Спитати ШІ" else note, fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                inner()
            }
        )
        TextButton(onClick = { useGemini = !useGemini; prefs.edit().putBoolean("ai_gemini", useGemini).apply(); note = "" }) {
            Text(if (useGemini) "Gemini" else "Claude", fontSize = 13.sp)
        }
        TextButton(onClick = { ask() }, enabled = query.isNotBlank()) { Text("Спитати") }
    }
}

/**
 * Картка проєкту: пишеш промт, кнопка копіює його й відкриває проєкт у браузері (вставляєш і надсилаєш сам).
 * Адреса проєкту лишається лише на планшеті (налаштування), у публічний код не потрапляє:
 * її вказують один раз кнопкою «Вказати адресу» зі скопійованого посилання claude.ai.
 */
@Composable
internal fun ProjectCard() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("launcher", android.content.Context.MODE_PRIVATE) }
    var url by remember { mutableStateOf(prefs.getString("project_url", "") ?: "") }
    var text by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    val clipboard = remember { context.getSystemService(android.content.ClipboardManager::class.java) }
    fun clipText() = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(glassFill()).padding(start = 20.dp, end = 8.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        androidx.compose.foundation.text.BasicTextField(
            value = text, onValueChange = { text = it }, singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier.weight(1f).padding(vertical = 16.dp),
            decorationBox = { inner ->
                if (text.isEmpty()) Text(if (note.isNotEmpty()) note else if (url.isEmpty()) "Проєкт: скопіюй його адресу й натисни «Вказати адресу»" else "Промт для проєкту",
                    fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                inner()
            }
        )
        if (url.isEmpty()) {
            TextButton(onClick = {
                val c = clipText()
                if (c.startsWith("https://claude.ai/")) { url = c; prefs.edit().putString("project_url", c).apply(); note = "" }
                else note = "У буфері немає посилання claude.ai"
            }) { Text("Вказати адресу", fontSize = 13.sp) }
        } else {
            TextButton(onClick = {
                if (text.isNotBlank()) clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("prompt", text))
                runCatching {
                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    note = if (text.isNotBlank()) "Промт скопійовано: вставте його в проєкті" else ""
                    text = ""
                }.onFailure { note = "Не вдалося відкрити проєкт" }
            }) { Text("Відкрити", fontSize = 13.sp) }
        }
    }
}

/** Які картки видно на головному: спокійний набір за замовчуванням, решту вмикають у меню довгого утримання. */
internal object CardPrefs {
    val all = listOf("clock" to "Годинник і дата", "calendar" to "Календар", "pc" to "Картка ПК",
        "phone" to "Картка телефона", "ai" to "Поле ШІ", "project" to "Картка проєкту")
    private val defaults = setOf("clock", "calendar", "pc", "phone")
    val enabled = mutableStateListOf<String>().apply { addAll(defaults) }
    private var loaded = false
    fun load(c: android.content.Context) {
        if (loaded) return
        loaded = true
        c.getSharedPreferences("launcher", android.content.Context.MODE_PRIVATE).getString("cards", null)
            ?.let { enabled.clear(); enabled.addAll(it.split(',').filter { k -> k.isNotBlank() }) }
    }
    fun on(key: String) = key in enabled
    fun toggle(c: android.content.Context, key: String) {
        if (key in enabled) enabled.remove(key) else enabled.add(key)
        c.getSharedPreferences("launcher", android.content.Context.MODE_PRIVATE).edit().putString("cards", enabled.joinToString(",")).apply()
    }
}

/** Цикл, що працює лише поки екран із CatPix на виду: у фоні й при вимкненому екрані нічого не тікає. */
@Composable
internal fun WhileStarted(block: suspend () -> Unit) {
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { block() }
    }
}

/** Рядок закріплених ярликів (веб-сторінки й інше), які надіслала система. Довге утримання прибирає. */
@Composable
internal fun PinnedRow() {
    val context = LocalContext.current
    LaunchedEffect(Unit) { PinStore.load(context) }
    if (PinStore.pins.isEmpty()) return
    androidx.compose.foundation.lazy.LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(PinStore.pins.toList(), key = { it.pkg + it.id }) { pin ->
            val icon = remember(pin) {
                runCatching {
                    val la = context.getSystemService(android.content.pm.LauncherApps::class.java)
                    val q = android.content.pm.LauncherApps.ShortcutQuery().setPackage(pin.pkg).setShortcutIds(listOf(pin.id))
                        .setQueryFlags(android.content.pm.LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
                    val info = la.getShortcuts(q, android.os.Process.myUserHandle())?.firstOrNull() ?: return@runCatching null
                    val d = la.getShortcutIconDrawable(info, 0) ?: return@runCatching null
                    val bmp = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
                    d.setBounds(0, 0, 64, 64); d.draw(android.graphics.Canvas(bmp))
                    bmp.asImageBitmap()
                }.getOrNull()
            }
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(glassFill())
                    .pointerInput(pin) {
                        detectTapGestures(
                            onTap = {
                                runCatching {
                                    context.getSystemService(android.content.pm.LauncherApps::class.java)
                                        .startShortcut(pin.pkg, pin.id, null, null, android.os.Process.myUserHandle())
                                }.onFailure { LauncherJournal.note(context, LauncherJournal.LaunchFailed()) }
                            },
                            onLongPress = { PinStore.remove(context, pin) })
                    }.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (icon != null) androidx.compose.foundation.Image(icon, null, Modifier.size(24.dp))
                Text(pin.label, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Дати лаунчера завжди українською, як і весь текст, хоч би яка мова в системі. */
internal val UkLocale: Locale = Locale("uk", "UA")
