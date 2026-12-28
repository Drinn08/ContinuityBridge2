package com.ecosystem.continuity.launcher

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import com.ecosystem.continuity.MainActivity
import com.ecosystem.continuity.overlay.CatView
import com.ecosystem.continuity.pc.PcBridge
import com.ecosystem.continuity.ui.Tint
import com.ecosystem.continuity.ui.clipboardText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext


// Частини екрана: картки, комірки, меню, папка. Винесено з LauncherScreen.kt без змін поведінки.

internal fun appInfo(context: android.content.Context, pkg: String) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

/** Картка комп'ютера: стан зв'язку, файли ПК, буфер і котик. */
@Composable
internal fun PcCard() {
    val context = LocalContext.current
    val ready by PcBridge.isReady.collectAsState()
    val name by PcBridge.pcName.collectAsState()
    val status by PcBridge.status.collectAsState()
    Row(
        Modifier.widthIn(max = 560.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp))
            .background(glassFill()).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Без зв'язку чи при економії заряду котик спить і нічого не малює
        var coat by remember { mutableStateOf(context.getSharedPreferences("pc", android.content.Context.MODE_PRIVATE).getString("pet", null) ?: "Рудик") }
        val saving = remember { context.getSystemService(android.os.PowerManager::class.java).isPowerSaveMode }
        // Поки CatPix не на екрані, котик не малює
        var catView by remember { mutableStateOf<CatView?>(null) }
        val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
        // Сповіщення чи дзвінок будять сплячого котика
        LaunchedEffect(catView) {
            launch { com.ecosystem.continuity.services.NotificationBridge.lastNote.collect { catView?.rouse() } }
            launch { com.ecosystem.continuity.services.NotificationBridge.callFlow.collect { catView?.rouse() } }
        }
        DisposableEffect(owner, catView) {
            val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
                if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) catView?.pause()
                if (e == androidx.lifecycle.Lifecycle.Event.ON_START) catView?.resume()
            }
            owner.lifecycle.addObserver(obs)
            onDispose { owner.lifecycle.removeObserver(obs) }
        }
        // Поки відкрито меню, папку чи діалог, котик на картці стоїть: вона не перемальовується разом з анімацією поверх
        // Читаємо стан через snapshotFlow: сама картка від цього не перескладається (раніше це давало важкий кадр на початку анімації)
        LaunchedEffect(catView) { snapshotFlow { CatGate.paused }.collect {
            // На паузі котик лежить у апаратному шарі: його контури не растеризуються щокадру разом із головним
            catView?.setLayerType(if (it) android.view.View.LAYER_TYPE_HARDWARE else android.view.View.LAYER_TYPE_NONE, null)
            if (it) catView?.pause() else catView?.resume()
        } }
        AndroidView(
            factory = { c -> CatView(c).also { it.autoSleepMs = 120_000L; catView = it } },
            update = { it.become(coat); it.mood = if (ready && !saving) CatView.Mood.CALM else CatView.Mood.SLEEP },
            // Дотик до котика міняє шубку; те саме бачать острівець і годинник планшета
            modifier = Modifier.size(if (ready) 64.dp else 44.dp).clickable {
                val coats = CatView.coats
                coat = coats[(coats.indexOfFirst { it.name == coat } + 1) % coats.size].name
                com.ecosystem.continuity.overlay.TabletOverlay.coat(context, coat)
            }
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f).widthIn(min = 96.dp)) {
            Text(if (ready) (name ?: "Комп'ютер") else "Комп'ютер", fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (ready) "З'єднано" else "Не підключено · $status", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!ready) PcButton("Повторити", Tint.Blue, true) { PcBridge.retry() } else {
        PcButton("Файли", Tint.Blue, ready) {
            PcBridge.openFiles.value = true
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        Spacer(Modifier.width(8.dp))
        PcButton("Миша", null, ready) { PcBridge.tabletInput() }
        Spacer(Modifier.width(8.dp))
        PcButton("Буфер", null, ready) {
            val text = context.clipboardText()
            if (text.isNotBlank()) PcBridge.sendClipboard(text)
            else context.startActivity(Intent(context, com.ecosystem.continuity.pc.ClipSendActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        }
    }
}

@Composable
internal fun PcButton(text: String, color: androidx.compose.ui.graphics.Color?, enabled: Boolean, onClick: () -> Unit) {
    // Кольором виділено лише головну дію, решта - просто світла напівпрозора заливка (без скла на склі)
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(if (enabled && color != null) color else androidx.compose.material3.MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = if (!enabled) MaterialTheme.colorScheme.onSurfaceVariant else if (color != null) Tint.Ink else Color.White)
    }
}

/** Один віджет. Якщо система його вже не знає (програму видалили), він тихо зникає. */
@Composable
internal fun WidgetCell(hub: WidgetHub, id: Int, onGone: () -> Unit) {
    val context = LocalContext.current
    val info = remember(id) { hub.info(id) }
    if (info == null) { LaunchedEffect(id) { onGone() }; return }
    val density = context.resources.displayMetrics.density
    val w = (info.minWidth / density).coerceIn(80f, 420f).dp
    val h = (info.minHeight / density).coerceIn(60f, 220f).dp
    Box(Modifier.size(w, h).clip(RoundedCornerShape(24.dp))) {
        AndroidView(
            factory = { c -> runCatching { hub.host.createView(c, id, info) }.getOrElse { android.view.View(c) } },
            modifier = Modifier.fillMaxSize()
        )
        Text(
            "×", Modifier.align(Alignment.TopEnd).clip(RoundedCornerShape(50)).clickable(onClick = onGone)
                .background(androidx.compose.material3.MaterialTheme.colorScheme.scrim.copy(alpha = 0.4f)).padding(horizontal = 10.dp, vertical = 2.dp),
            fontSize = 16.sp
        )
    }
}

/** Картка телефона. Поки телефон не вміє віддавати дані планшету, чесно кажемо, що чекаємо. */
@Composable
internal fun PhoneCard() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val phone by PcBridge.phone.collectAsState()
    val notes by PcBridge.phoneNotes.collectAsState()
    val info = phone
    Column(
        Modifier.padding(top = 10.dp).widthIn(max = 560.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp))
            .background(glassFill()).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Телефон", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Spacer(Modifier.width(12.dp))
            Text(
                // Чесно: без зв'язку так і пишемо, нічого не вигадуємо
                if (info == null) "не підключено"
                else "${info.first} · ${info.second}%" + if (info.third) " · заряджається" else "",
                fontSize = 12.sp, modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            androidx.compose.material3.TextButton(onClick = {
                val text = context.getSystemService(android.content.ClipboardManager::class.java)
                    ?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                if (text.isNotBlank()) PcBridge.sendClipboard(text)
            }) { Text("Буфер на ПК", fontSize = 12.sp) }
        }
        if (info != null) notes.forEach { (title, text) ->
            Text(if (text.isBlank()) title else "$title: $text", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Темна напівпрозора основа скла: вирівнює яскравість шпалер під текстом. */
/** Скло панелей і карток: колір із теми (шпалер), а не зашитий. */
@androidx.compose.runtime.Composable
internal fun glassFill(): Color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.45f)

/**
 * Відповідь на дотик одразу при натисканні: елемент пружно стискається й так само повертається.
 * Пружина, а не крива за часом, тому рух можна перервати посередині.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.touch(onClick: () -> Unit, onLong: (() -> Unit)? = null): Modifier {
    var pressed by remember { mutableStateOf(false) }
    val reduced = rememberReducedMotion()
    val click by rememberUpdatedState(onClick)
    val long by rememberUpdatedState(onLong)
    // Дотик: пружина без відскоку (малий елемент 1.0/1400); без анімацій системи - без стискання
    val scale = androidx.compose.animation.core.animateFloatAsState(
        if (pressed && !reduced) Motion.PressScale else 1f, Motion.press, label = "press"
    )
    return this.graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .pointerInput(Unit) {
            detectTapGestures(
                onPress = { pressed = true; tryAwaitRelease(); pressed = false },
                onTap = { click() },
                onLongPress = { long?.invoke() }
            )
        }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DockIcon(app: AppEntry, onClick: () -> Unit, onLong: () -> Unit) {
    Image(
        app.icon, app.label,
        Modifier.size(64.dp).touch(onClick, onLong).padding(4.dp)
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AppCell(app: AppEntry, onClick: () -> Unit, onLong: (() -> Unit)?) {
    Column(
        Modifier.touch(onClick, onLong).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Image(app.icon, app.label, Modifier.size((56 * LauncherSettings.iconScale).dp))
        if (LauncherSettings.labels) {
            Spacer(Modifier.height(6.dp))
            Text(app.label, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

/** Папка: чотири значки в рамці. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FolderCell(folder: FolderItem, byPkg: Map<String, AppEntry>, onClick: (Offset) -> Unit, onLong: (() -> Unit)?) {
    var center by remember { mutableStateOf(Offset.Zero) }
    Column(
        Modifier.onGloballyPositioned { center = it.boundsInRoot().center }.touch({ onClick(center) }, onLong).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(5.dp)) {
            val shown = folder.pkgs.mapNotNull { byPkg[it] }.take(4)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                for (row in shown.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (a in row) Image(a.icon, null, Modifier.size(21.dp))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(folder.name, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

/** Меню всіх програм з пошуком. */
@Composable
internal fun Drawer(apps: List<AppEntry>, onClose: () -> Unit, onLong: (AppEntry) -> Unit, handle: Modifier, onPull: (Float) -> Unit = {}, onPullEnd: (Float) -> Unit = {}) {
    // Потягнули вниз на початку списку: меню їде за пальцем, а відпущене - закривається або повертається
    val pullConnection = remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            var pulled = false
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (pulled && available.y != 0f) { onPull(available.y); return androidx.compose.ui.geometry.Offset(0f, available.y) }
                return androidx.compose.ui.geometry.Offset.Zero
            }
            override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (available.y > 0f && source == androidx.compose.ui.input.nestedscroll.NestedScrollSource.Drag) { pulled = true; onPull(available.y); return androidx.compose.ui.geometry.Offset(0f, available.y) }
                return androidx.compose.ui.geometry.Offset.Zero
            }
            override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                if (!pulled) return androidx.compose.ui.unit.Velocity.Zero
                pulled = false; onPullEnd(available.y); return available
            }
        }
    }
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    val shown = remember(apps, query) { if (query.isBlank()) apps else apps.filter { it.label.contains(query, ignoreCase = true) } }
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .statusBarsPadding().navigationBarsPadding().padding(horizontal = 32.dp, vertical = 20.dp)
    ) {
        // Смужка зверху: за неї меню можна потягнути вниз
        Box(handle.fillMaxWidth().height(28.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.width(44.dp).height(4.dp).clip(RoundedCornerShape(50)).background(androidx.compose.material3.MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)))
        }
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().widthIn(max = 560.dp), singleLine = true,
            placeholder = { Text("Пошук програм") }, shape = RoundedCornerShape(50)
        )
        Spacer(Modifier.height(16.dp))
        LazyVerticalGrid(GridCells.Adaptive(96.dp), Modifier.weight(1f).nestedScroll(pullConnection), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(shown, key = { it.component.flattenToString() }) { app ->
                AppCell(app, onClick = { LauncherApps.launch(context, app); onClose() }, onLong = { onLong(app) })
            }
        }
        Box(Modifier.fillMaxWidth().height(56.dp).clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null, onClick = onClose), contentAlignment = Alignment.Center) {
            Text("Закрити", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun FolderWindow(
    folder: FolderItem, byPkg: Map<String, AppEntry>, onClose: () -> Unit, onOpen: (AppEntry) -> Unit, onLong: (AppEntry) -> Unit
) {
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(folder.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(12.dp))
            LazyVerticalGrid(GridCells.Adaptive(88.dp), Modifier.heightIn(max = 360.dp)) {
                items(folder.pkgs.mapNotNull { byPkg[it] }, key = { it.pkg }) { app ->
                    AppCell(app, onClick = { onOpen(app) }, onLong = { onLong(app) })
                }
            }
        }
    }
}

internal class MenuScope(val close: () -> Unit)

@Composable
internal fun Menu(title: String, onClose: () -> Unit, content: @Composable MenuScope.() -> Unit) {
    Dialog(onDismissRequest = onClose) {
        Column(Modifier.clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(vertical = 12.dp)) {
            Text(title, Modifier.padding(horizontal = 24.dp, vertical = 10.dp), fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            MenuScope(onClose).content()
        }
    }
}

@Composable
internal fun MenuScope.Option(text: String, onClick: () -> Unit) {
    Text(text, Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp), fontSize = 15.sp)
}

@Composable
internal fun NameDialog(initial: String, onClose: () -> Unit, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    Dialog(onDismissRequest = onClose) {
        Column(Modifier.clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(24.dp)) {
            Text("Назва папки", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text("Папка") })
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClose) { Text("Скасувати") }
                TextButton({ onDone(name.trim()) }) { Text("Готово") }
            }
        }
    }
}


/** Анімації вимкнено в системі (множник 0): тоді без пружин і стискань. */
@Composable
internal fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    val system = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    return system || !LauncherSettings.animations
}

/** Папка: панель виростає зі значка (0.9/700), згортається назад у нього; фон темніє разом із рухом. */
@Composable
internal fun FolderOverlay(
    folder: FolderItem, origin: Offset, reduced: Boolean, byPkg: Map<String, AppEntry>,
    onClose: () -> Unit, onOpen: (AppEntry) -> Unit, onLong: (AppEntry) -> Unit
) {
    val scope = rememberCoroutineScope()
    val s = remember { Animatable(if (reduced) 1f else 0f) }
    var box by remember { mutableStateOf(IntSize(1, 1)) }
    var rootAt by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(Unit) { if (!reduced) withContext(FullMotion) { s.animateTo(1f, Motion.quickIn) } }
    fun close() { scope.launch { if (!reduced) withContext(FullMotion) { s.animateTo(0f, Motion.quickOut) }; onClose() } }
    BackHandler { close() }
    Box(
        Modifier.fillMaxSize().onSizeChanged { box = it }.onGloballyPositioned { rootAt = it.positionInRoot() }
            .drawBehind { drawRect(Color.Black, alpha = 0.45f * s.value.coerceIn(0f, 1f)) }
            .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) { close() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.graphicsLayer {
                compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
                val p = s.value
                val k = 0.25f + 0.75f * p
                scaleX = k; scaleY = k
                alpha = p.coerceIn(0f, 1f)
                translationX = (origin.x - rootAt.x - box.width / 2f) * (1f - p)
                translationY = (origin.y - rootAt.y - box.height / 2f) * (1f - p)
            }.clip(RoundedCornerShape(28.dp)).background(androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f))
                .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {}
                .padding(20.dp).widthIn(min = 260.dp, max = 560.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(folder.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(12.dp))
            LazyVerticalGrid(GridCells.Adaptive(88.dp), Modifier.heightIn(max = 360.dp)) {
                items(folder.pkgs.mapNotNull { byPkg[it] }, key = { it.pkg }) { app ->
                    AppCell(app, onClick = { onOpen(app); close() }, onLong = { onLong(app) })
                }
            }
        }
    }
}


/** Шторка сповіщень (потрібен дозвіл EXPAND_STATUS_BAR, він звичайний і видається при встановленні). */
internal fun expandNotifications(context: android.content.Context) {
    runCatching {
        val service = context.getSystemService("statusbar")
        Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel").invoke(service)
    }
}


/** Рух за власними пружинами лаунчера: масштаб анімацій системи (у планшеті 0,5) їх не скорочує до непомітного. */
internal object FullMotion : androidx.compose.ui.MotionDurationScale {
    override val scaleFactor: Float get() = 1f
}

/** Колір тексту просто на шпалерах: у світлій темі шпалери лишаються темними, тому текст білий; у меню й діалогах колір із теми. */
@androidx.compose.runtime.Composable
internal fun homeInk(): androidx.compose.ui.graphics.Color =
    if (LauncherSettings.theme == "light") androidx.compose.ui.graphics.Color.White else androidx.compose.material3.MaterialTheme.colorScheme.onBackground

/** Ставить котика картки ПК на паузу на час анімацій і діалогів. */
internal object CatGate { var paused by androidx.compose.runtime.mutableStateOf(false) }
