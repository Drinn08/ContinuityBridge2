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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.withTimeoutOrNull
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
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
    object HomeMenu : Sheet
    object Cards : Sheet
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
    var drawerTarget by remember { mutableStateOf(0f) }
    fun glide(to: Float, velocity: Float, tap: Boolean) {
        drawerTarget = to
        scope.launch {
            // Усе вікно: 0.9 після змаху, 1.0 після дотику; без анімацій системи - миттєво
            withContext(FullMotion) { drawerPos.animateTo(to, if (reduced) snap() else if (tap) Motion.sheet else Motion.fling, initialVelocity = velocity) }
        }
    }
    fun setDrawer(on: Boolean) = glide(if (on) 1f else 0f, 0f, true)
    var lastUp by remember { mutableStateOf(true) }   // куди тягнули останнім: вгору чи вниз
    // live[0] - положення меню, що оновлюється одразу під час жесту (Animatable встигає з відставанням), live[1] - 1, поки палець на екрані
    val live = remember { floatArrayOf(0f, 0f) }
    val drawerDrag = rememberDraggableState { dy ->
        if (dy != 0f) lastUp = dy < 0f
        val base = if (live[1] == 1f) live[0] else drawerPos.value
        val next = base - dy / screenH
        // М'який край: за межами рух гальмується
        val shown = if (next > 1f) 1f + (next - 1f) * 0.25f else next.coerceAtLeast(0f)
        live[0] = shown
        scope.launch { drawerPos.snapTo(shown) }
    }
    val onDrawerRelease: (Float) -> Unit = { v ->
        // Кінець вибираємо за тим, куди донесе імпульс, а не лише за місцем
        val cur = if (live[1] == 1f) live[0] else drawerPos.value
        live[1] = 0f
        val projected = cur - decay.calculateTargetValue(0f, v) / screenH
        // Без помітної швидкості (повільне чи різке відпускання) вирішує, куди тягнули і чи пройдено чверть шляху
        val border = if (kotlin.math.abs(v) < 300f) (if (lastUp) 0.25f else 0.75f) else 0.5f
        glide(if (projected > border) 1f else 0f, -v / screenH, false)
    }
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    LaunchedEffect(Bench.request) {
        if (!Bench.request) return@LaunchedEffect
        Bench.request = false
        LauncherSettings.show = false
        scope.launch {
        val act = context as? android.app.Activity ?: return@launch
        val fk = home.items.firstOrNull { it is FolderItem }?.let { (it as FolderItem).key }
        try { runBench(act, { setDrawer(it) },
            if (fk != null) ({ sheet = Sheet.Folder(fk, androidx.compose.ui.geometry.Offset(300f, 400f)) }) else null,
            { sheet = null }) } finally { Bench.running = false; Bench.variant = 0; LauncherSettings.show = true }
        }
    }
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

    val desk = rememberDeskMode()
    val deskNow by androidx.compose.runtime.rememberUpdatedState(desk && LauncherSettings.hideSamsungBar)
    val lifeOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifeOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME && deskNow) SamsungBar.hide(context)
            if (e == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) SamsungBar.restore(context)
        }
        lifeOwner.lifecycle.addObserver(obs)
        onDispose { lifeOwner.lifecycle.removeObserver(obs); SamsungBar.restore(context) }
    }
    LaunchedEffect(desk, LauncherSettings.hideSamsungBar) { if (desk && LauncherSettings.hideSamsungBar) SamsungBar.hide(context) else SamsungBar.restore(context) }
    val busy by remember { derivedStateOf { drawerPos.value > 0.01f || sheet != null || LauncherSettings.show } }
    // Котик оживає лише через 0,4 с після закриття меню: його кадри не потрапляють у кінець анімації
    var homeStill by remember { mutableStateOf(false) }
    LaunchedEffect(busy) {
        if (busy) { CatGate.paused = true; homeStill = true }
        else { kotlinx.coroutines.delay(400); CatGate.paused = false; homeStill = false }
    }
    // Вертикальний жест на всьому головному: вгору - меню програм, вниз - шторка сповіщень (екран тягнеться з опором)
    val pull = remember { Animatable(0f) }
    val viewConfig = androidx.compose.ui.platform.LocalViewConfiguration.current
    val rootGesture = Modifier.pointerInput(desk) {
        val slop = viewConfig.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            android.util.Log.d("CatPixGesture", "down at ${down.position} pos=${drawerPos.value} drag=${dragItem != null} sheet=${sheet != null}")
            if (desk || drawerPos.value > 0.5f || dragItem != null || sheet != null) return@awaitEachGesture
            val tracker = VelocityTracker().also { it.addPosition(down.uptimeMillis, down.position) }
            var started = false
            var mode = 0            // 1 - тягнемо меню програм, 2 - шторку сповіщень
            var total = 0f
            var longFired = false
            while (true) {
                val event = if (!started && !longFired) withTimeoutOrNull(viewConfig.longPressTimeoutMillis) { awaitPointerEvent(PointerEventPass.Initial) }
                            else awaitPointerEvent(PointerEventPass.Initial)
                if (event == null) {
                    // Довге утримання на порожньому місці: меню головного екрана
                    if (dragItem == null && sheet == null && cellBounds.values.none { it.contains(down.position) }) {
                        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        sheet = Sheet.HomeMenu
                    }
                    longFired = true
                    continue
                }
                val ch = event.changes.firstOrNull { it.id == down.id } ?: break
                if (dragItem != null) return@awaitEachGesture
                tracker.addPosition(ch.uptimeMillis, ch.position)
                val delta = ch.position - down.position
                val release = {
                    android.util.Log.d("CatPixGesture", "release mode=$mode total=$total pos=${drawerPos.value}")
                    val v = tracker.calculateVelocity().y
                    if (mode == 1) onDrawerRelease(v)
                    else {
                        if (total > 110.dp.toPx() || v > 1800f) expandNotifications(context)
                        scope.launch { withContext(FullMotion) { pull.animateTo(0f, Motion.quickOut) } }
                    }
                }
                if (!started) {
                    if (kotlin.math.abs(delta.x) > slop * 1.5f && kotlin.math.abs(delta.x) > kotlin.math.abs(delta.y)) return@awaitEachGesture   // горизонталь: гортання сторінок
                    if (kotlin.math.abs(delta.y) > slop && kotlin.math.abs(delta.y) > kotlin.math.abs(delta.x) * 1.5f) {
                        started = true
                        android.util.Log.d("CatPixGesture", "start delta=$delta")
                        mode = if (delta.y < 0 || drawerPos.value > 0.02f) 1 else 2
                        live[0] = drawerPos.value; live[1] = if (mode == 1) 1f else 0f
                        total = delta.y
                        if (mode == 1) drawerDrag.dispatchRawDelta(delta.y) else scope.launch { pull.snapTo(minOf(total * 0.35f, 80.dp.toPx())) }
                        ch.consume()
                        if (!ch.pressed) { release(); break }
                    } else if (!ch.pressed) return@awaitEachGesture
                    continue
                }
                val dy = ch.positionChange().y
                total += dy
                if (mode == 1) drawerDrag.dispatchRawDelta(dy)
                else scope.launch { pull.snapTo(minOf(maxOf(total, 0f) * 0.35f, 80.dp.toPx())) }
                ch.consume()
                if (!ch.pressed) { release(); break }
            }
        }
    }
    val scrimC = androidx.compose.material3.MaterialTheme.colorScheme.scrim
    val scrimBrush = remember(scrimC) { androidx.compose.ui.graphics.Brush.verticalGradient(listOf(scrimC.copy(alpha = 0.6f), scrimC.copy(alpha = 0.2f), scrimC.copy(alpha = 0.5f))) }
    Box(
        Modifier.fillMaxSize()
            // Легке затемнення шпалер, щоб білий текст читався на будь-яких
            .drawBehind { if (!Bench.noScrim && drawerPos.value <= 0.01f && sheet == null) drawRect(scrimBrush) }
            .onSizeChanged { screenH = it.height.toFloat().coerceAtLeast(1f) }
            .then(rootGesture)
            .statusBarsPadding().navigationBarsPadding()
    ) {
        // Зверху посередині сидить острівець: картку опускаємо під нього
        if (!desk && !Bench.hideHome) androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides homeInk()) { Column(
            Modifier.fillMaxSize()
                // Смик вниз по головному тягне екран услід за пальцем і відкриває шторку сповіщень
                                .graphicsLayer {
                    translationY = pull.value
                }
                .padding(start = 32.dp, end = 32.dp, top = 64.dp, bottom = 20.dp)
        ) {
            // Широкий екран: дашборд ліворуч, картки ПК і телефона праворуч; вузький: усе в колонку
            if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 840) {
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Box(Modifier.weight(1f)) { Dashboard() }
                    Column(Modifier.weight(1f)) { if (CardPrefs.on("pc")) PcCard(); if (CardPrefs.on("phone")) PhoneCard() }
                }
            } else {
                Dashboard()
                if (CardPrefs.on("pc")) PcCard()
                if (CardPrefs.on("phone")) PhoneCard()
            }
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
                    val cols = maxOf(3, (maxWidth / (112.dp * LauncherSettings.gridScale)).toInt())
                    val rows = maxOf(1, ((maxHeight - 28.dp) / 104.dp).toInt())
                    val per = cols * rows
                    val pages = maxOf(1, (home.items.size + per - 1) / per)
                    val pager = rememberPagerState { pages }
                    var origin by remember { mutableStateOf(Offset.Zero) }
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    val screenW = with(density) { androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp.toPx() }
                    val edge = with(density) { 56.dp.toPx() }

                    // Розмір місця під значок: за ним решта значків плавно розсувається, поки один тягнуть
                    val slotW = with(density) { maxWidth.toPx() / cols }
                    val slotH = with(density) { ((maxHeight - 28.dp).toPx() - 8.dp.toPx() * (rows - 1)) / rows + 8.dp.toPx() }
                    val reflow: Pair<Int, Int>? = run {
                        val d = dragItem ?: return@run null
                        if (dragDist < 24f) return@run null
                        val hit = cellBounds.entries.firstOrNull { it.key != d.id && it.value.contains(dragPos) } ?: return@run null
                        val rel = (dragPos.x - hit.value.left) / hit.value.width
                        if (d is AppItem && rel in 0.3f..0.7f) return@run null
                        val target = home.items.indexOfFirst { it.id == hit.key }
                        val from = home.items.indexOfFirst { it.id == d.id }
                        if (target < 0 || from < 0) return@run null
                        var to = target + if (rel > 0.5f) 1 else 0
                        if (from < to) to -= 1
                        from to to
                    }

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
                                                val index = page * per + r * cols + c
                                                val newIndex = reflow?.let { (from, to) ->
                                                    when {
                                                        from < to && index in (from + 1)..to -> index - 1
                                                        from > to && index in to until from -> index + 1
                                                        else -> index
                                                    }
                                                } ?: index
                                                val sameSlotPage = newIndex / per == index / per
                                                val shiftX by androidx.compose.animation.core.animateFloatAsState(
                                                    if (sameSlotPage) ((newIndex % per) % cols - (index % per) % cols) * slotW else 0f, Motion.layout, label = "sx")
                                                val shiftY by androidx.compose.animation.core.animateFloatAsState(
                                                    if (sameSlotPage) ((newIndex % per) / cols - (index % per) / cols) * slotH else 0f, Motion.layout, label = "sy")
                                                Box(
                                                    Modifier
                                                        .onGloballyPositioned { cellBounds[item.id] = it.boundsInRoot() }
                                                        .graphicsLayer { alpha = if (dragItem?.id == item.id) 0.25f else 1f; translationX = shiftX; translationY = shiftY }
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
                        .background(glassFill()).padding(horizontal = 12.dp, vertical = 6.dp),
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
                        Modifier.clip(RoundedCornerShape(50)).background(glassFill())
                            .clickable { setDrawer(true) }.padding(horizontal = 28.dp, vertical = 12.dp)
                    ) { Text("Програми", fontSize = 14.sp, fontWeight = FontWeight.Medium) }
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(glassFill())
                            .clickable { sheet = Sheet.PickWidget }.padding(horizontal = 22.dp, vertical = 12.dp)
                    ) { Text("Віджет", fontSize = 14.sp, fontWeight = FontWeight.Medium) }
                }
            }
        } }

        DeskLayer(desk) { DeskScreen(apps, byPkg, home, hub, onPickWidget = { sheet = Sheet.PickWidget }, onContext = { sheet = Sheet.HomeMenu }) }

        // Меню завжди готове, але за екраном: відкриття - лише рух шару, без важкого першого складання
        Box(Modifier.fillMaxSize().graphicsLayer {
            // Лише зсув: прозорість усього шару змушувала б малювати сотні значків через окремий буфер
            translationY = (1f - drawerPos.value) * size.height
            // Меню малюється в буфер один раз, під час руху рухається готова картинка: відеочіп планшета не перемальовує сотні значків щокадру
            compositingStrategy = if (Bench.noBuffer) androidx.compose.ui.graphics.CompositingStrategy.Auto else androidx.compose.ui.graphics.CompositingStrategy.Auto
        }) {
            Drawer(
                apps, onClose = { setDrawer(false) }, onLong = { sheet = Sheet.DrawerApp(it.pkg) },
                handle = Modifier.draggable(drawerDrag, Orientation.Vertical, onDragStopped = { onDrawerRelease(it) }),
                onPull = { drawerDrag.dispatchRawDelta(it) }, onPullEnd = { onDrawerRelease(it) }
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

    if (LauncherSettings.show) SettingsDialog { LauncherSettings.show = false }

    sheet?.let { current ->
        val close = { sheet = null }
        when (current) {
            is Sheet.PickWidget -> {
                // Список віджетів збирається у фоні: діалог з'являється одразу
                var loaded by remember { mutableStateOf<List<android.appwidget.AppWidgetProviderInfo>?>(null) }
                LaunchedEffect(Unit) {
                    loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        hub.providers().distinctBy { "${it.loadLabel(context.packageManager)}|${it.minWidth}x${it.minHeight}" }
                            .sortedBy { p -> listOf("calendar", "clock", "weather", "music", "keep", "photos").indexOfFirst { p.provider.packageName.contains(it) }.let { if (it < 0) 99 else it } }
                    }
                }
                val providers = loaded.orEmpty()
                Dialog(onDismissRequest = close) {
                    Column(Modifier.clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(vertical = 12.dp)) {
                        Text("Віджет", Modifier.padding(horizontal = 24.dp, vertical = 10.dp), fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 420.dp)) {
                            items(providers.size) { i ->
                                val info = providers[i]
                                val pm = context.packageManager
                                val iconPic = remember(info) { runCatching { info.loadIcon(context, 0)?.toBitmap(96, 96)?.asImageBitmap() }.getOrNull() }
                                Row(
                                    Modifier.fillMaxWidth().clickable { close(); startWidget(info) }.padding(horizontal = 24.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    iconPic?.let { Image(it, null, Modifier.size(36.dp)) }
                                    Text("${info.loadLabel(pm)}", Modifier.weight(1f), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val dens = context.resources.displayMetrics.density
                                    val pw = (maxOf(info.minWidth, info.minResizeWidth) / dens).toInt(); val ph = (maxOf(info.minHeight, info.minResizeHeight) / dens).toInt()
                                    if (pw > 0 && ph > 0) Text("$pw×$ph", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
            is Sheet.HomeMenu -> Menu("Головний екран", close) {
                Option("Додати віджет") { sheet = Sheet.PickWidget }
                Option("Змінити шпалери") {
                    close()
                    runCatching { context.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SET_WALLPAPER), "Шпалери")) }
                }
                Option("Усі програми") { close(); setDrawer(true) }
                Option("Картки на головному…") { sheet = Sheet.Cards }
                Option("Налаштування CatPix") { close(); LauncherSettings.show = true }
                Option(if (desk) "Вимкнути режим стіл" else "Увімкнути режим стіл") { DeskPrefs.set(context, if (desk) "off" else "on"); close() }
                Option("Режим стіл: автоматично за клавіатурою") { DeskPrefs.set(context, "auto"); close() }
            }
            is Sheet.Cards -> Menu("Картки на головному", close) {
                CardPrefs.all.forEach { (key, name) ->
                    Option((if (CardPrefs.on(key)) "✓  " else "○  ") + name) { CardPrefs.toggle(context, key) }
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
