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

/** Що зараз показано поверх головного екрана. */
private sealed interface Sheet {
    data class HomeApp(val pkg: String) : Sheet
    data class DrawerApp(val pkg: String) : Sheet
    data class Folder(val key: String, val origin: Offset) : Sheet
    data class FolderMenu(val key: String) : Sheet
    data class FolderApp(val key: String, val pkg: String) : Sheet
    data class PickFolder(val pkg: String) : Sheet
    data class DockApp(val pkg: String) : Sheet
    object PickWidget : Sheet
    data class Name(val pkg: String?, val key: String?, val initial: String) : Sheet
}

/**
 * Головний екран лаунчера: картка ПК, програми й папки, меню програм (кнопка чи свайп знизу вгору).
 * [packagesTick] росте, коли програми встановили чи видалили, [homePresses] - при натисканні «Додому».
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LauncherScreen(packagesTick: Int, homePresses: Int, hub: WidgetHub) {
    val context = LocalContext.current
    val home = remember { HomeModel(context) }
    var apps by remember { mutableStateOf(emptyList<AppEntry>()) }
    val scope = rememberCoroutineScope()
    val reduced = rememberReducedMotion()
    // 0 - меню закрите, 1 - відкрите; палець веде його один до одного, а відпущене воно котиться за імпульсом
    val drawerPos = remember { Animatable(0f) }
    val drawer by remember { derivedStateOf { drawerPos.value > 0.5f } }
    var screenH by remember { mutableStateOf(1f) }
    val decay = rememberSplineBasedDecay<Float>()
    fun glide(to: Float, velocity: Float, tap: Boolean) {
        scope.launch {
            // Усе вікно: 0.9 після змаху, 1.0 після дотику; без анімацій системи - миттєво
            withContext(FullMotion) { drawerPos.animateTo(to, if (reduced) snap() else spring(if (tap) 1f else 0.9f, 300f), initialVelocity = velocity) }
        }
    }
    fun setDrawer(on: Boolean) = glide(if (on) 1f else 0f, 0f, true)
    val drawerDrag = rememberDraggableState { dy ->
        scope.launch {
            val next = drawerPos.value - dy / screenH
            // М'який край: за межами рух гальмується
            drawerPos.snapTo(if (next > 1f) 1f + (next - 1f) * 0.25f else next.coerceAtLeast(0f))
        }
    }
    val onDrawerRelease: (Float) -> Unit = { v ->
        // Кінець вибираємо за тим, куди донесе імпульс, а не лише за місцем
        val projected = drawerPos.value - decay.calculateTargetValue(0f, v) / screenH
        glide(if (projected > 0.5f) 1f else 0f, -v / screenH, false)
    }
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    // Перетягування значків: що тягнемо, де палець (у координатах вікна), чи справді зсунулись, межі комірок
    var dragItem by remember { mutableStateOf<Item?>(null) }
    var dragPos by remember { mutableStateOf(Offset.Zero) }
    var dragDist by remember { mutableStateOf(0f) }
    var lastDragEnd by remember { mutableStateOf(0L) }
    var lastFlip by remember { mutableStateOf(0L) }
    val cellBounds = remember { mutableMapOf<String, Rect>() }
    val view = LocalView.current
    fun open(app: AppEntry, from: Rect?) {
        val options = if (reduced || from == null) null else
            android.app.ActivityOptions.makeScaleUpAnimation(
                view, from.left.toInt(), from.top.toInt(), from.width.toInt(), from.height.toInt()
            ).toBundle()
        LauncherApps.launch(context, app, options)
    }

    LaunchedEffect(packagesTick) { apps = withContext(Dispatchers.Default) { LauncherApps.load(context) } }
    LaunchedEffect(Unit) { PcBridge.loadSaved(context) }
    // «Додому» закриває меню й вікна
    LaunchedEffect(homePresses) { setDrawer(false); sheet = null }
    // Додавання віджета: система може попросити дозвіл і показати налаштування віджета
    var pending by remember { mutableStateOf<Pair<Int, android.appwidget.AppWidgetProviderInfo>?>(null) }
    fun finishWidget(ok: Boolean) {
        val p = pending ?: return
        pending = null
        if (ok) home.addWidget(p.first) else hub.delete(p.first)
    }
    val configure = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { finishWidget(it.resultCode == android.app.Activity.RESULT_OK) }
    fun afterBind() {
        val p = pending ?: return
        val cfg = p.second.configure
        if (cfg == null) finishWidget(true)
        else configure.launch(
            Intent(android.appwidget.AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).setComponent(cfg)
                .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, p.first)
        )
    }
    val bindPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { if (it.resultCode == android.app.Activity.RESULT_OK) afterBind() else finishWidget(false) }
    fun startWidget(info: android.appwidget.AppWidgetProviderInfo) {
        val id = hub.allocate()
        if (id < 0) return
        pending = id to info
        if (hub.bind(id, info.provider)) afterBind() else bindPermission.launch(hub.bindIntent(id, info.provider))
    }
    val byPkg = remember(apps) { apps.associateBy { it.pkg } }

    BackHandler(enabled = sheet != null || drawer) { if (sheet != null) sheet = null else setDrawer(false) }

    Box(
        Modifier.fillMaxSize()
            // Легке затемнення шпалер, щоб білий текст читався на будь-яких
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0x66000000), Color(0x26000000), Color(0x80000000))))
            .onSizeChanged { screenH = it.height.toFloat().coerceAtLeast(1f) }
            .statusBarsPadding().navigationBarsPadding()
    ) {
        // Зверху посередині сидить острівець: картку опускаємо під нього
        Column(
            Modifier.fillMaxSize()
                // Смик вниз по головному відкриває шторку сповіщень
                .pointerInput(Unit) {
                    var total = 0f
                    detectVerticalDragGestures(
                        onDragStart = { total = 0f },
                        onVerticalDrag = { _, dy -> total += dy },
                        onDragEnd = { if (total > 160.dp.toPx()) expandNotifications(context) }
                    )
                }
                .padding(start = 32.dp, end = 32.dp, top = 64.dp, bottom = 20.dp)
        ) {
            PcCard()
            PhoneCard()
            if (home.widgets.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                androidx.compose.foundation.lazy.LazyRow(Modifier.heightIn(max = 220.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(home.widgets.toList(), key = { it }) { id ->
                        WidgetCell(hub, id, onGone = { hub.delete(id); home.removeWidget(id) })
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            if (home.items.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        "Тут порожньо. Відкрий меню програм і довго тримай програму, щоб додати її сюди.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
                    )
                }
            } else {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val cols = maxOf(3, (maxWidth / 112.dp).toInt())
                    val rows = maxOf(1, ((maxHeight - 28.dp) / 104.dp).toInt())
                    val per = cols * rows
                    val pages = maxOf(1, (home.items.size + per - 1) / per)
                    val pager = rememberPagerState { pages }
                    var origin by remember { mutableStateOf(Offset.Zero) }
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    val screenW = with(density) { androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp.toPx() }
                    val edge = with(density) { 56.dp.toPx() }

                    fun finishDrag() {
                        val item = dragItem ?: return
                        dragItem = null
                        lastDragEnd = System.currentTimeMillis()
                        if (dragDist < 24f) {
                            // Утримали без руху: звичайне меню значка
                            sheet = when (item) {
                                is AppItem -> Sheet.HomeApp(item.pkg)
                                is FolderItem -> Sheet.FolderMenu(item.key)
                            }
                            return
                        }
                        val hit = cellBounds.entries.firstOrNull { it.key != item.id && it.value.contains(dragPos) } ?: return
                        val r = hit.value
                        val rel = (dragPos.x - r.left) / r.width
                        if (item is AppItem && rel in 0.3f..0.7f) { home.mergeInto(item.id, hit.key); return }
                        val target = home.items.indexOfFirst { it.id == hit.key }
                        val from = home.items.indexOfFirst { it.id == item.id }
                        if (target < 0 || from < 0) return
                        var to = target + if (rel > 0.5f) 1 else 0
                        if (from < to) to -= 1
                        home.move(item.id, to)
                    }

                    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
                        HorizontalPager(pager, Modifier.fillMaxSize().padding(bottom = 28.dp), userScrollEnabled = dragItem == null) { page ->
                            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (r in 0 until rows) Row(Modifier.weight(1f).fillMaxWidth()) {
                                    for (c in 0 until cols) {
                                        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                            val item = home.items.getOrNull(page * per + r * cols + c)
                                            if (item != null) key(item.id) {
                                                DisposableEffect(item.id) { onDispose { cellBounds.remove(item.id) } }
                                                Box(
                                                    Modifier
                                                        .onGloballyPositioned { cellBounds[item.id] = it.boundsInRoot() }
                                                        .graphicsLayer { alpha = if (dragItem?.id == item.id) 0.25f else 1f }
                                                        .pointerInput(item.id) {
                                                            detectDragGesturesAfterLongPress(
                                                                onDragStart = { off ->
                                                                    dragItem = item; dragDist = 0f
                                                                    dragPos = (cellBounds[item.id]?.topLeft ?: Offset.Zero) + off
                                                                },
                                                                onDrag = { change, delta ->
                                                                    change.consume()
                                                                    dragPos += delta
                                                                    dragDist += delta.getDistance()
                                                                    // Біля краю гортаємо сторінку, але не частіше за раз на 0,7 с
                                                                    val now = System.currentTimeMillis()
                                                                    if (now - lastFlip > 700) {
                                                                        val go = if (dragPos.x < edge) -1 else if (dragPos.x > screenW - edge) 1 else 0
                                                                        val next = pager.currentPage + go
                                                                        if (go != 0 && next in 0 until pages) {
                                                                            lastFlip = now
                                                                            scope.launch { pager.animateScrollToPage(next) }
                                                                        }
                                                                    }
                                                                },
                                                                onDragEnd = { finishDrag() },
                                                                onDragCancel = { dragItem = null }
                                                            )
                                                        }
                                                ) {
                                                    when (item) {
                                                        is AppItem -> byPkg[item.pkg]?.let { app ->
                                                            AppCell(app, onClick = {
                                                                if (dragItem == null && System.currentTimeMillis() - lastDragEnd > 400) open(app, cellBounds[item.id])
                                                            }, onLong = null)
                                                        }
                                                        is FolderItem -> FolderCell(item, byPkg, onClick = {
                                                            if (dragItem == null && System.currentTimeMillis() - lastDragEnd > 400) sheet = Sheet.Folder(item.key, it)
                                                        }, onLong = null)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (pages > 1) Row(
                            Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            repeat(pages) { i ->
                                Box(Modifier.size(7.dp).clip(CircleShape).background(Color.White.copy(alpha = if (i == pager.currentPage) 0.95f else 0.35f)))
                            }
                        }
                        // Піднятий значок їде за пальцем
                        dragItem?.let { item ->
                            Box(
                                Modifier.width(96.dp)
                                    .offset { IntOffset((dragPos.x - origin.x - 48.dp.toPx()).roundToInt(), (dragPos.y - origin.y - 56.dp.toPx()).roundToInt()) }
                                    .graphicsLayer { scaleX = 1.12f; scaleY = 1.12f; shadowElevation = 24f }
                            ) {
                                when (item) {
                                    is AppItem -> byPkg[item.pkg]?.let { AppCell(it, onClick = {}, onLong = null) }
                                    is FolderItem -> FolderCell(item, byPkg, onClick = {}, onLong = null)
                                }
                            }
                        }
                    }
                }
            }
            if (home.dock.isNotEmpty()) {
                Row(
                    Modifier.align(Alignment.CenterHorizontally).clip(RoundedCornerShape(28.dp))
                        .background(GlassFill).padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    for (pkg in home.dock) byPkg[pkg]?.let { app ->
                        DockIcon(app, onClick = { LauncherApps.launch(context, app) }, onLong = { sheet = Sheet.DockApp(pkg) })
                    }
                }
            }
            // Нижня смужка: натиснути або смикнути вгору - меню програм
            Box(
                Modifier.fillMaxWidth().height(72.dp).draggable(drawerDrag, Orientation.Vertical, onDragStopped = { onDrawerRelease(it) }),
                contentAlignment = Alignment.Center
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(GlassFill)
                            .clickable { setDrawer(true) }.padding(horizontal = 28.dp, vertical = 12.dp)
                    ) { Text("Програми", fontSize = 14.sp, fontWeight = FontWeight.Medium) }
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(GlassFill)
                            .clickable { sheet = Sheet.PickWidget }.padding(horizontal = 22.dp, vertical = 12.dp)
                    ) { Text("Віджет", fontSize = 14.sp, fontWeight = FontWeight.Medium) }
                }
            }
        }

        // Меню завжди готове, але за екраном: відкриття - лише рух шару, без важкого першого складання
        Box(Modifier.fillMaxSize().graphicsLayer {
            // Лише зсув: прозорість усього шару змушувала б малювати сотні значків через окремий буфер
            translationY = (1f - drawerPos.value) * size.height
        }) {
            Drawer(
                apps, onClose = { setDrawer(false) }, onLong = { sheet = Sheet.DrawerApp(it.pkg) },
                handle = Modifier.draggable(drawerDrag, Orientation.Vertical, onDragStopped = { onDrawerRelease(it) })
            )
        }

        // Папка розкривається зі свого значка й туди ж згортається
        (sheet as? Sheet.Folder)?.let { current ->
            val folder = home.items.firstOrNull { it is FolderItem && it.key == current.key } as? FolderItem
            if (folder == null) sheet = null else FolderOverlay(folder, current.origin, reduced, byPkg,
                onClose = { sheet = null },
                onOpen = { app -> LauncherApps.launch(context, app) },
                onLong = { sheet = Sheet.FolderApp(folder.key, it.pkg) })
        }
    }

    sheet?.let { current ->
        val close = { sheet = null }
        when (current) {
            is Sheet.PickWidget -> {
                val providers = remember { hub.providers() }
                Dialog(onDismissRequest = close) {
                    Column(Modifier.clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(vertical = 12.dp)) {
                        Text("Віджет", Modifier.padding(horizontal = 24.dp, vertical = 10.dp), fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 420.dp)) {
                            items(providers.size) { i ->
                                val info = providers[i]
                                val pm = context.packageManager
                                Text(
                                    "${info.loadLabel(pm)}",
                                    Modifier.fillMaxWidth().clickable { close(); startWidget(info) }.padding(horizontal = 24.dp, vertical = 12.dp),
                                    fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
            is Sheet.DockApp -> Menu(byPkg[current.pkg]?.label ?: "", close) {
                Option("Прибрати з дока") { home.removeFromDock(current.pkg); close() }
            }
            is Sheet.HomeApp -> Menu(byPkg[current.pkg]?.label ?: "", close) {
                if (current.pkg !in home.dock && home.dock.size < 5) Option("У док") { home.addToDock(current.pkg); close() }
                Option("У папку…") { sheet = Sheet.PickFolder(current.pkg) }
                Option("Прибрати з головного") { home.remove(current.pkg); close() }
                Option("Про програму") { appInfo(context, current.pkg); close() }
            }
            is Sheet.DrawerApp -> Menu(byPkg[current.pkg]?.label ?: "", close) {
                if (!home.contains(current.pkg)) Option("На головний екран") { home.add(current.pkg); close(); setDrawer(false) }
                Option("Про програму") { appInfo(context, current.pkg); close() }
            }
            is Sheet.FolderMenu -> {
                val folder = home.items.firstOrNull { it is FolderItem && it.key == current.key } as? FolderItem
                Menu(folder?.name ?: "", close) {
                    Option("Перейменувати") { sheet = Sheet.Name(null, current.key, folder?.name ?: "") }
                    Option("Розібрати папку") { home.dissolve(current.key); close() }
                }
            }
            is Sheet.Folder -> {}
            is Sheet.FolderApp -> Menu(byPkg[current.pkg]?.label ?: "", close) {
                Option("Винести на головний") { home.takeOut(current.pkg); close() }
            }
            is Sheet.PickFolder -> Menu("Куди покласти?", close) {
                for (f in home.items.filterIsInstance<FolderItem>()) Option(f.name) { home.moveToFolder(current.pkg, f.key); close() }
                Option("Нова папка…") { sheet = Sheet.Name(current.pkg, null, "") }
            }
            is Sheet.Name -> NameDialog(current.initial, close) { name ->
                if (current.key != null) home.rename(current.key, name) else home.newFolder(current.pkg!!, name)
                close()
            }
        }
    }
}

private fun appInfo(context: android.content.Context, pkg: String) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

/** Картка комп'ютера: стан зв'язку, файли ПК, буфер і котик. */
@Composable
private fun PcCard() {
    val context = LocalContext.current
    val ready by PcBridge.isReady.collectAsState()
    val name by PcBridge.pcName.collectAsState()
    val status by PcBridge.status.collectAsState()
    Row(
        Modifier.widthIn(max = 560.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp))
            .background(GlassFill).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Без зв'язку чи при економії заряду котик спить і нічого не малює
        var coat by remember { mutableStateOf(context.getSharedPreferences("pc", android.content.Context.MODE_PRIVATE).getString("pet", null) ?: "Рудик") }
        val saving = remember { context.getSystemService(android.os.PowerManager::class.java).isPowerSaveMode }
        AndroidView(
            factory = { c -> CatView(c) },
            update = { it.become(coat); it.mood = if (ready && !saving) CatView.Mood.CALM else CatView.Mood.SLEEP },
            // Дотик до котика міняє шубку; те саме бачать острівець і годинник планшета
            modifier = Modifier.size(if (ready) 64.dp else 44.dp).clickable {
                val coats = CatView.coats
                coat = coats[(coats.indexOfFirst { it.name == coat } + 1) % coats.size].name
                com.ecosystem.continuity.overlay.TabletOverlay.coat(context, coat)
            }
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(if (ready) (name ?: "Комп'ютер") else "Комп'ютер", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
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
private fun PcButton(text: String, color: androidx.compose.ui.graphics.Color?, enabled: Boolean, onClick: () -> Unit) {
    // Кольором виділено лише головну дію, решта - просто світла напівпрозора заливка (без скла на склі)
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(if (enabled && color != null) color else Color(0x26FFFFFF))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 18.dp, vertical = 10.dp)
    ) {
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = if (!enabled) MaterialTheme.colorScheme.onSurfaceVariant else if (color != null) Tint.Ink else Color.White)
    }
}

/** Один віджет. Якщо система його вже не знає (програму видалили), він тихо зникає. */
@Composable
private fun WidgetCell(hub: WidgetHub, id: Int, onGone: () -> Unit) {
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
                .background(Color(0x66000000)).padding(horizontal = 10.dp, vertical = 2.dp),
            fontSize = 16.sp
        )
    }
}

/** Картка телефона. Поки телефон не вміє віддавати дані планшету, чесно кажемо, що чекаємо. */
@Composable
private fun PhoneCard() {
    Row(
        Modifier.padding(top = 10.dp).widthIn(max = 560.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp))
            .background(GlassFill).padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Телефон", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Spacer(Modifier.width(12.dp))
        val phone by PcBridge.phone.collectAsState()
        val info = phone
        Text(
            if (info == null) "Чекаю на телефон: заряд з'явиться тут"
            else "${info.first} · ${info.second}%" + if (info.third) " · заряджається" else "",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Темна напівпрозора основа скла: вирівнює яскравість шпалер під текстом. */
private val GlassFill = Color(0x73121316)

/**
 * Відповідь на дотик одразу при натисканні: елемент пружно стискається й так само повертається.
 * Пружина, а не крива за часом, тому рух можна перервати посередині.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.touch(onClick: () -> Unit, onLong: (() -> Unit)? = null): Modifier {
    var pressed by remember { mutableStateOf(false) }
    val reduced = rememberReducedMotion()
    val click by rememberUpdatedState(onClick)
    val long by rememberUpdatedState(onLong)
    // Дотик: пружина без відскоку (малий елемент 1.0/1400); без анімацій системи - без стискання
    val scale = androidx.compose.animation.core.animateFloatAsState(
        if (pressed && !reduced) 0.93f else 1f, androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 1400f), label = "press"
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
private fun DockIcon(app: AppEntry, onClick: () -> Unit, onLong: () -> Unit) {
    Image(
        app.icon, app.label,
        Modifier.size(64.dp).touch(onClick, onLong).padding(4.dp)
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppCell(app: AppEntry, onClick: () -> Unit, onLong: (() -> Unit)?) {
    Column(
        Modifier.touch(onClick, onLong).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Image(app.icon, app.label, Modifier.size(56.dp))
        Spacer(Modifier.height(6.dp))
        Text(app.label, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

/** Папка: чотири значки в рамці. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderCell(folder: FolderItem, byPkg: Map<String, AppEntry>, onClick: (Offset) -> Unit, onLong: (() -> Unit)?) {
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
private fun Drawer(apps: List<AppEntry>, onClose: () -> Unit, onLong: (AppEntry) -> Unit, handle: Modifier) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    val shown = remember(apps, query) { if (query.isBlank()) apps else apps.filter { it.label.contains(query, ignoreCase = true) } }
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background.copy(alpha = 0.985f))
            .statusBarsPadding().navigationBarsPadding().padding(horizontal = 32.dp, vertical = 20.dp)
    ) {
        // Смужка зверху: за неї меню можна потягнути вниз
        Box(handle.fillMaxWidth().height(28.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.width(44.dp).height(4.dp).clip(RoundedCornerShape(50)).background(Color(0x66FFFFFF)))
        }
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().widthIn(max = 560.dp), singleLine = true,
            placeholder = { Text("Пошук програм") }, shape = RoundedCornerShape(50)
        )
        Spacer(Modifier.height(16.dp))
        LazyVerticalGrid(GridCells.Adaptive(96.dp), Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(shown, key = { it.component.flattenToString() }) { app ->
                AppCell(app, onClick = { LauncherApps.launch(context, app); onClose() }, onLong = { onLong(app) })
            }
        }
        Box(Modifier.fillMaxWidth().height(56.dp).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
            Text("Закрити", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun FolderWindow(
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

private class MenuScope(val close: () -> Unit)

@Composable
private fun Menu(title: String, onClose: () -> Unit, content: @Composable MenuScope.() -> Unit) {
    Dialog(onDismissRequest = onClose) {
        Column(Modifier.clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(vertical = 12.dp)) {
            Text(title, Modifier.padding(horizontal = 24.dp, vertical = 10.dp), fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            MenuScope(onClose).content()
        }
    }
}

@Composable
private fun MenuScope.Option(text: String, onClick: () -> Unit) {
    Text(text, Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp), fontSize = 15.sp)
}

@Composable
private fun NameDialog(initial: String, onClose: () -> Unit, onDone: (String) -> Unit) {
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
private fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/** Папка: панель виростає зі значка (0.9/700), згортається назад у нього; фон темніє разом із рухом. */
@Composable
private fun FolderOverlay(
    folder: FolderItem, origin: Offset, reduced: Boolean, byPkg: Map<String, AppEntry>,
    onClose: () -> Unit, onOpen: (AppEntry) -> Unit, onLong: (AppEntry) -> Unit
) {
    val scope = rememberCoroutineScope()
    val s = remember { Animatable(if (reduced) 1f else 0f) }
    var box by remember { mutableStateOf(IntSize(1, 1)) }
    var rootAt by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(Unit) { if (!reduced) withContext(FullMotion) { s.animateTo(1f, spring(0.9f, 700f)) } }
    fun close() { scope.launch { if (!reduced) withContext(FullMotion) { s.animateTo(0f, spring(1f, 700f)) }; onClose() } }
    BackHandler { close() }
    Box(
        Modifier.fillMaxSize().onSizeChanged { box = it }.onGloballyPositioned { rootAt = it.positionInRoot() }
            .drawBehind { drawRect(Color.Black, alpha = 0.45f * s.value.coerceIn(0f, 1f)) }
            .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) { close() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.graphicsLayer {
                val p = s.value
                val k = 0.25f + 0.75f * p
                scaleX = k; scaleY = k
                alpha = p.coerceIn(0f, 1f)
                translationX = (origin.x - rootAt.x - box.width / 2f) * (1f - p)
                translationY = (origin.y - rootAt.y - box.height / 2f) * (1f - p)
            }.clip(RoundedCornerShape(28.dp)).background(Color(0xE61A1B1F))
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
private fun expandNotifications(context: android.content.Context) {
    runCatching {
        val service = context.getSystemService("statusbar")
        Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel").invoke(service)
    }
}


/** Рух за власними пружинами лаунчера: масштаб анімацій системи (у планшеті 0,5) їх не скорочує до непомітного. */
private object FullMotion : androidx.compose.ui.MotionDurationScale {
    override val scaleFactor: Float get() = 1f
}
