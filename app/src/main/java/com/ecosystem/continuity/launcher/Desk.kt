package com.ecosystem.continuity.launcher

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.Uri
import android.os.BatteryManager
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ecosystem.continuity.pc.PcBridge
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Режим «стіл» за зразком Windows 11 (власні вигляд і значки): піктограми зліва зверху, панель завдань
 * знизу з центральним «Пуском», системна область справа. Панель видно лише всередині CatPix.
 * Вмикається сам, коли підключена клавіатура (`Configuration.keyboard`), або вручну з меню головного екрана.
 */
internal object DeskPrefs {
    /** auto - за клавіатурою, on - завжди, off - ніколи. */
    var mode by mutableStateOf("auto")
    fun load(c: Context) { mode = c.getSharedPreferences("launcher", Context.MODE_PRIVATE).getString("desk", "auto") ?: "auto" }
    fun set(c: Context, m: String) {
        mode = m
        c.getSharedPreferences("launcher", Context.MODE_PRIVATE).edit().putString("desk", m).apply()
    }
}

@Composable
internal fun rememberDeskMode(): Boolean {
    val context = LocalContext.current
    val cfg = LocalConfiguration.current
    LaunchedEffect(Unit) { DeskPrefs.load(context) }
    val keyboardNow = cfg.keyboard != Configuration.KEYBOARD_NOKEYS && cfg.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_YES
    // Чохол-клавіатура при під'єднанні "мигає": вмикаємо стіл через пів секунди, а повертаємо планшет через дві
    var keyboard by remember { mutableStateOf(keyboardNow) }
    LaunchedEffect(keyboardNow) { if (keyboard != keyboardNow) { delay(if (keyboardNow) 500 else 2000); keyboard = keyboardNow } }
    return when (DeskPrefs.mode) { "on" -> true; "off" -> false; else -> keyboard }
}

/** Плавний вхід у стіл і вихід із нього: шар з'являється з легким збільшенням, зникає навпаки. */
@Composable
internal fun DeskLayer(desk: Boolean, content: @Composable () -> Unit) {
    val t = remember { Animatable(if (desk) 1f else 0f) }
    LaunchedEffect(desk) { withContext(FullMotion) { t.animateTo(if (desk) 1f else 0f, Motion.layout) } }
    if (desk || t.value > 0.01f) Box(Modifier.fillMaxSize().graphicsLayer {
        alpha = t.value.coerceIn(0f, 1f); val k = 1.03f - 0.03f * t.value; scaleX = k; scaleY = k
    }) { content() }
}

/** Закріплені на панелі завдань; поки користувач нічого не міняв - це док головного екрана. */
private fun loadPins(c: Context): List<String>? =
    c.getSharedPreferences("launcher", Context.MODE_PRIVATE).getString("desk_pins", null)?.split('\n')?.filter { it.isNotBlank() }

private fun appIntent(action: String, pkg: String) = Intent(action, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

@Composable
private fun Modifier.hoverBg(selected: Boolean = false): Modifier {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    val ink = MaterialTheme.colorScheme.onSurface
    return this.hoverable(src).background(if (selected) ink.copy(alpha = 0.16f) else if (hovered) ink.copy(alpha = 0.09f) else Color.Transparent)
}

@Composable
private fun AppMenu(open: Boolean, onDismiss: () -> Unit, app: AppEntry, pinned: Boolean, onOpen: () -> Unit, onPin: () -> Unit, onMove: (() -> Unit)?) {
    val context = LocalContext.current
    DropdownMenu(open, onDismiss) {
        DropdownMenuItem({ Text("Відкрити") }, { onDismiss(); onOpen() })
        onMove?.let { DropdownMenuItem({ Text("Перенести на інший стіл") }, { onDismiss(); it() }) }
        DropdownMenuItem({ Text(if (pinned) "Відкріпити від панелі" else "Закріпити на панелі") }, { onDismiss(); onPin() })
        DropdownMenuItem({ Text("Відомості про програму") }, { onDismiss(); runCatching { context.startActivity(appIntent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app.pkg)) } })
        DropdownMenuItem({ Text("Видалити") }, { onDismiss(); runCatching { context.startActivity(appIntent(Intent.ACTION_DELETE, app.pkg)) } })
    }
}

/** Недавні програми, запущені з CatPix (без жодних дозволів системи). */
private fun loadRecents(c: Context): List<String> =
    c.getSharedPreferences("launcher", Context.MODE_PRIVATE).getString("recents", "")!!.split('\n').filter { it.isNotBlank() }

private fun Modifier.onRightClick(action: () -> Unit): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            if (e.type == PointerEventType.Press && e.buttons.isSecondaryPressed) {
                action(); e.changes.forEach { it.consume() }
            }
        }
    }
}

@Composable
internal fun DeskScreen(apps: List<AppEntry>, byPkg: Map<String, AppEntry>, home: HomeModel, onContext: () -> Unit) {
    val context = LocalContext.current
    var startOpen by remember { mutableStateOf(false) }
    var seed by remember { mutableStateOf("") }
    var help by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<String?>(null) }
    var recents by remember { mutableStateOf(loadRecents(context)) }
    // Два робочі столи: довге утримання піктограми переносить її на інший стіл, Ctrl+1 і Ctrl+2 перемикають
    val prefs = remember { context.getSharedPreferences("launcher", Context.MODE_PRIVATE) }
    var desk by remember { mutableStateOf(prefs.getInt("desk_no", 0)) }
    var onTwo by remember { mutableStateOf(prefs.getString("desk2", "")!!.split("\n").filter { it.isNotEmpty() }.toSet()) }
    var pins by remember { mutableStateOf(loadPins(context) ?: home.dock.toList()) }
    fun switchDesk(n: Int) { desk = n; selected = null; prefs.edit().putInt("desk_no", n).apply() }
    fun moveIcon(pkg: String) {
        onTwo = if (pkg in onTwo) onTwo - pkg else onTwo + pkg
        prefs.edit().putString("desk2", onTwo.joinToString("\n")).apply()
    }
    fun togglePin(pkg: String) {
        pins = if (pkg in pins) pins - pkg else pins + pkg
        prefs.edit().putString("desk_pins", pins.joinToString("\n")).apply()
    }
    val focus = remember { FocusRequester() }
    fun launch(app: AppEntry) {
        LauncherApps.launch(context, app)
        recents = (listOf(app.pkg) + recents.filter { it != app.pkg }).take(6)
        context.getSharedPreferences("launcher", Context.MODE_PRIVATE).edit().putString("recents", recents.joinToString("\n")).apply()
        startOpen = false
    }
    LaunchedEffect(startOpen) { if (!startOpen) { seed = ""; runCatching { focus.requestFocus() } } }

    val icons = remember(home.items.toList(), byPkg) {
        home.items.flatMap { if (it is AppItem) listOf(it.pkg) else (it as FolderItem).pkgs }.mapNotNull { byPkg[it] }.distinctBy { it.pkg }
    }
    val shown = icons.filter { (it.pkg in onTwo) == (desk == 1) }
    val pinned = pins.mapNotNull { byPkg[it] }
    val running = recents.mapNotNull { byPkg[it] }.filter { it.pkg !in pins }.take(4)
    var rows by remember { mutableStateOf(5) }
    fun moveSel(d: Int) {
        if (shown.isEmpty()) return
        val i = shown.indexOfFirst { it.pkg == selected }
        selected = shown[if (i < 0) 0 else (i + d).coerceIn(0, shown.lastIndex)].pkg
    }

    Box(
        Modifier.fillMaxSize().focusRequester(focus).focusable()
            .onPreviewKeyEvent { e ->
                if (e.type == KeyEventType.KeyUp && (e.key == Key.MetaLeft || e.key == Key.MetaRight)) { startOpen = !startOpen; return@onPreviewKeyEvent true }
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    // Ctrl+1 / Ctrl+2 - робочі столи, Ctrl+Пробіл або клавіша Win - Пуск, Esc - закрити
                    e.isCtrlPressed && e.key == Key.One -> { switchDesk(0); true }
                    e.isCtrlPressed && e.key == Key.Two -> { switchDesk(1); true }
                    e.isCtrlPressed && e.key == Key.Spacebar -> { startOpen = !startOpen; true }
                    e.key == Key.Escape && (startOpen || help) -> { startOpen = false; help = false; true }
                    // F1 або Ctrl+/ - пам'ятка комбінацій
                    e.key == Key.F1 || (e.isCtrlPressed && e.key == Key.Slash) -> { help = !help; true }
                    // Alt+Tab: назад до попередньої програми, запущеної з CatPix (чужі вікна система не віддає)
                    e.isAltPressed && e.key == Key.Tab -> { recents.getOrNull(1)?.let { byPkg[it] }?.let(::launch); true }
                    startOpen -> false
                    // Стрілки й Enter ходять по піктограмах, будь-яка літера чи цифра відкриває пошук
                    e.key == Key.DirectionDown -> { moveSel(1); true }
                    e.key == Key.DirectionUp -> { moveSel(-1); true }
                    e.key == Key.DirectionRight -> { moveSel(rows); true }
                    e.key == Key.DirectionLeft -> { moveSel(-rows); true }
                    (e.key == Key.Enter || e.key == Key.NumPadEnter) && selected != null -> { byPkg[selected]?.let(::launch); true }
                    !e.isCtrlPressed && !e.isAltPressed && !e.isMetaPressed && Character.isLetterOrDigit(e.utf16CodePoint) -> {
                        seed = String(Character.toChars(e.utf16CodePoint)); startOpen = true; true
                    }
                    else -> false
                }
            }
            .onRightClick { onContext() }
            .pointerInput(Unit) { detectTapGestures(onTap = { selected = null; startOpen = false }, onLongPress = { onContext() }) }
    ) {
        // Піктограми стола: колонками зверху вниз, зліва направо
        BoxWithConstraints(Modifier.fillMaxSize().padding(bottom = 56.dp)) {
            val r = maxOf(1, ((maxHeight - 24.dp) / 100.dp).toInt())
            SideEffect { rows = r }
            Row(Modifier.padding(start = 12.dp, top = 12.dp)) {
                shown.chunked(r).forEach { col ->
                    Column {
                        col.forEach { app ->
                            DeskIcon(app, selected == app.pkg, app.pkg in pins,
                                onTap = { if (selected == app.pkg) launch(app) else selected = app.pkg },
                                onOpen = { launch(app) }, onMove = { moveIcon(app.pkg) }, onPin = { togglePin(app.pkg) })
                        }
                    }
                }
            }
        }

        // Пуск виїжджає пружиною над панеллю
        val start = remember { Animatable(0f) }
        LaunchedEffect(startOpen) { withContext(FullMotion) { start.animateTo(if (startOpen) 1f else 0f, if (startOpen) Motion.quickIn else Motion.quickOut) } }
        // Прогрів: Пуск один раз складається невидимо, тож перше справжнє відкриття не гальмує
        var warm by remember { mutableStateOf(true) }
        LaunchedEffect(Unit) { delay(1200); warm = false }
        if (start.value > 0.01f || warm) {
            StartMenu(apps, pinned.ifEmpty { icons.take(12) }, recents.mapNotNull { byPkg[it] }, seed, warm && !startOpen, ::launch, { startOpen = false },
                Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp).graphicsLayer {
                    alpha = start.value.coerceIn(0f, 1f); translationY = (1f - start.value) * 40.dp.toPx()
                    val s = 0.96f + 0.04f * start.value; scaleX = s; scaleY = s
                })
        }

        if (help) ShortcutSheet(Modifier.align(Alignment.Center))

        Taskbar(startOpen, { startOpen = !startOpen }, pinned, running, ::launch, ::togglePin, desk, ::switchDesk, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun DeskIcon(app: AppEntry, selected: Boolean, pinned: Boolean, onTap: () -> Unit, onOpen: () -> Unit, onMove: () -> Unit, onPin: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier.width(88.dp).height(96.dp).padding(4.dp).clip(RoundedCornerShape(12.dp))
                .hoverBg(selected)
                .then(if (selected) Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)) else Modifier)
                .onRightClick { menu = true }
                .pointerInput(Unit) { detectTapGestures(onTap = { onTap() }, onDoubleTap = { onOpen() }, onLongPress = { onMove() }) },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(4.dp))
            Image(app.icon, null, Modifier.size(48.dp))
            Text(app.label, fontSize = 11.sp, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis, lineHeight = 13.sp)
        }
        AppMenu(menu, { menu = false }, app, pinned, onOpen, onPin, onMove)
    }
}

/** Кнопка панелі: наведення, видиме виділення клавіатурою (Tab, Enter, Пробіл), підказка, правий клік. */
@Composable
private fun TaskButton(active: Boolean, label: String, onClick: () -> Unit, onSecondary: (() -> Unit)? = null, content: @Composable BoxScope.() -> Unit) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    val focused by src.collectIsFocusedAsState()
    var tip by remember { mutableStateOf(false) }
    LaunchedEffect(hovered) { if (hovered) { delay(500); tip = true } else tip = false }
    val ink = MaterialTheme.colorScheme.onSurface
    Box(Modifier.size(44.dp)) {
        Box(
            Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp))
                .background(if (active) ink.copy(alpha = 0.2f) else if (hovered) ink.copy(alpha = 0.1f) else Color.Transparent)
                .then(if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)) else Modifier)
                .hoverable(src).focusable(interactionSource = src)
                .onKeyEvent { e ->
                    if (e.type == KeyEventType.KeyUp && (e.key == Key.Enter || e.key == Key.NumPadEnter || e.key == Key.Spacebar)) { onClick(); true } else false
                }
                .let { m -> if (onSecondary != null) m.onRightClick(onSecondary) else m }
                .pointerInput(Unit) { detectTapGestures(onTap = { onClick() }) },
            contentAlignment = Alignment.Center, content = content
        )
        if (tip || focused) Box(
            Modifier.align(Alignment.TopCenter).wrapContentSize(unbounded = true).offset(y = (-40).dp)
                .clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.inverseSurface)
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) { Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.inverseOnSurface, maxLines = 1) }
    }
}

@Composable
private fun Taskbar(startOpen: Boolean, onStart: () -> Unit, pinned: List<AppEntry>, running: List<AppEntry>, onLaunch: (AppEntry) -> Unit, onPin: (String) -> Unit, desk: Int, onDesk: (Int) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var battery by remember { mutableStateOf(-1) }
    WhileStarted {   // лише поки екран на виду
        while (true) {
            now = System.currentTimeMillis()
            val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            battery = i?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100) } ?: -1
            delay(30_000 - now % 30_000)
        }
    }
    val phone by PcBridge.phone.collectAsState()
    val pcReady by PcBridge.isReady.collectAsState()
    val ink = MaterialTheme.colorScheme.onSurface
    Box(modifier.fillMaxWidth().height(56.dp).background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f)).padding(horizontal = 12.dp)) {
        Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TaskButton(startOpen, "Пуск", onStart) {
                // Власний значок «Пуск»: дев'ять крапок
                Canvas(Modifier.size(24.dp)) {
                    val r = size.minDimension / 12f
                    for (x in 0..2) for (y in 0..2) drawCircle(ink, r, Offset(size.width * (0.2f + 0.3f * x), size.height * (0.2f + 0.3f * y)))
                }
            }
            Row(
                Modifier.height(36.dp).width(170.dp).clip(RoundedCornerShape(18.dp)).hoverBg().background(ink.copy(alpha = 0.1f))
                    .pointerInput(Unit) { detectTapGestures(onTap = { onStart() }) }.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) { Text("Пошук", fontSize = 13.sp, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            pinned.forEach { app -> TaskIcon(app, false, onLaunch, onPin, pinned = true) }
            if (running.isNotEmpty()) Box(Modifier.width(1.dp).height(24.dp).background(ink.copy(alpha = 0.25f)))
            running.forEach { app -> TaskIcon(app, true, onLaunch, onPin, pinned = false) }
        }
        // Системна область: зв'язок, заряд планшета й телефона, годинник і дата
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                for (n in 0..1) Box(
                    Modifier.height(28.dp).width(34.dp).clip(RoundedCornerShape(8.dp))
                        .background(if (desk == n) MaterialTheme.colorScheme.primary.copy(alpha = 0.85f) else ink.copy(alpha = 0.1f))
                        .pointerInput(n) { detectTapGestures(onTap = { onDesk(n) }) },
                    contentAlignment = Alignment.Center
                ) { Text("${n + 1}", fontSize = 13.sp, color = if (desk == n) MaterialTheme.colorScheme.onPrimary else ink) }
            }
            Text(if (pcReady) "ПК" else "ПК —", fontSize = 12.sp, color = if (pcReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            phone?.let { Text("Тел. ${it.second}%", fontSize = 12.sp) }
            if (battery >= 0) Text("Планшет $battery%", fontSize = 12.sp)
            Column(horizontalAlignment = Alignment.End) {
                Text(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(now)), fontSize = 13.sp, fontWeight = FontWeight.Medium, style = TextStyle(fontFeatureSettings = "tnum"))
                Text(SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(Date(now)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun TaskIcon(app: AppEntry, running: Boolean, onLaunch: (AppEntry) -> Unit, onPin: (String) -> Unit, pinned: Boolean) {
    var menu by remember { mutableStateOf(false) }
    Box {
        TaskButton(false, app.label, { onLaunch(app) }, { menu = true }) {
            Image(app.icon, app.label, Modifier.size(28.dp))
            if (running) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 2.dp).size(width = 12.dp, height = 3.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
        }
        AppMenu(menu, { menu = false }, app, pinned, { onLaunch(app) }, { onPin(app.pkg) }, null)
    }
}

@Composable
private fun StartMenu(apps: List<AppEntry>, pinned: List<AppEntry>, recents: List<AppEntry>, seed: String, warmup: Boolean, onLaunch: (AppEntry) -> Unit, onClose: () -> Unit, modifier: Modifier) {
    var tf by remember { mutableStateOf(TextFieldValue(seed, TextRange(seed.length))) }
    val query = tf.text
    var sel by remember { mutableStateOf(0) }
    var showAll by remember { mutableStateOf(false) }
    val sorted = remember(apps) { apps.sortedBy { it.label.lowercase() } }
    val results = remember(query, apps) {
        if (query.isBlank()) emptyList() else apps.filter { it.label.contains(query.trim(), ignoreCase = true) }.sortedBy { !it.label.startsWith(query.trim(), ignoreCase = true) }
    }
    val grid = query.isBlank() && !showAll
    val list = when { query.isNotBlank() -> results; showAll -> sorted; else -> pinned.take(18) }
    val focus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) { if (!warmup) runCatching { focus.requestFocus() } }
    LaunchedEffect(sel, grid) { if (!grid && sel in list.indices) runCatching { listState.animateScrollToItem(maxOf(0, sel - 3)) } }
    Column(
        modifier.width(560.dp).heightIn(max = 560.dp).clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f)).padding(20.dp)
            .pointerInput(Unit) { detectTapGestures(onTap = {}) }
    ) {
        Box(Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)).padding(horizontal = 18.dp), contentAlignment = Alignment.CenterStart) {
            BasicTextField(
                tf, { tf = it; sel = 0 }, singleLine = true, modifier = Modifier.fillMaxWidth().focusRequester(focus)
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) false
                        else when (e.key) {
                            Key.Escape -> { onClose(); true }
                            Key.DirectionDown -> { sel = minOf(sel + if (grid) 6 else 1, maxOf(0, list.size - 1)); true }
                            Key.DirectionUp -> { sel = maxOf(sel - if (grid) 6 else 1, 0); true }
                            Key.DirectionRight -> if (grid) { sel = minOf(sel + 1, maxOf(0, list.size - 1)); true } else false
                            Key.DirectionLeft -> if (grid) { sel = maxOf(sel - 1, 0); true } else false
                            Key.Enter, Key.NumPadEnter -> { list.getOrNull(sel)?.let(onLaunch); true }
                            else -> false
                        }
                    },
                textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox = { inner ->
                    if (query.isEmpty()) Text("Знайти програму", fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    inner()
                }
            )
        }
        Spacer(Modifier.height(16.dp))
        if (!grid) {
            LazyColumn(Modifier.weight(1f, fill = false), state = listState) {
                items(list.size) { i ->
                    val app = list[i]
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).hoverBg(i == sel)
                            .pointerInput(app) { detectTapGestures(onTap = { onLaunch(app) }) }.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) { Image(app.icon, null, Modifier.size(32.dp)); Text(app.label, fontSize = 15.sp) }
                }
            }
            if (query.isBlank()) Text("‹ Закріплені", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 8.dp).clip(RoundedCornerShape(8.dp)).pointerInput(Unit) { detectTapGestures(onTap = { showAll = false; sel = 0 }) }.padding(6.dp))
        } else {
            Text("Закріплені", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            pinned.take(18).chunked(6).forEachIndexed { r, row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEachIndexed { c, app ->
                        Column(
                            Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).hoverBg(r * 6 + c == sel).pointerInput(app) { detectTapGestures(onTap = { onLaunch(app) }) }.padding(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) { Image(app.icon, null, Modifier.size(40.dp)); Text(app.label, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    repeat(6 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            Text("Усі програми ›", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 8.dp).clip(RoundedCornerShape(8.dp)).pointerInput(Unit) { detectTapGestures(onTap = { showAll = true; sel = 0 }) }.padding(6.dp))
            if (recents.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("Недавні", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                recents.take(4).forEach { app ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).hoverBg().pointerInput(app) { detectTapGestures(onTap = { onLaunch(app) }) }.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Image(app.icon, null, Modifier.size(28.dp)); Text(app.label, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutSheet(modifier: Modifier) {
    val rows = listOf(
        "Win або Ctrl+Пробіл" to "Пуск", "Просто писати" to "Пошук програми", "Стрілки, Enter" to "Вибрати й відкрити значок",
        "Ctrl+1, Ctrl+2" to "Робочі столи", "Alt+Tab" to "Попередня програма з CatPix", "Правий клік" to "Меню значка",
        "Утримання значка" to "На інший стіл", "F1 або Ctrl+/" to "Ця пам'ятка", "Esc" to "Закрити",
    )
    Column(modifier.width(460.dp).clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.97f)).padding(24.dp)
        .pointerInput(Unit) { detectTapGestures(onTap = {}) }, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Комбінації клавіш", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        rows.forEach { (k, v) ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(k, fontSize = 14.sp, fontWeight = FontWeight.Medium); Text(v, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
