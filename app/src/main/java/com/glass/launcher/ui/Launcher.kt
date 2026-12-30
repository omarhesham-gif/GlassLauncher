package com.glass.launcher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.glass.launcher.core.AppItem
import com.glass.launcher.core.Apps
import com.glass.launcher.core.Prefs
import com.glass.launcher.core.SystemState
import com.glass.launcher.core.Wallpaper
import com.glass.launcher.core.tr
import com.glass.launcher.service.GlassOverlayService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

private fun swap(a: String, b: String) {
    val h = Prefs.homeApps.toMutableList(); val d = Prefs.dockApps.toMutableList()
    fun put(old: String, new: String) {
        val i = h.indexOf(old); if (i >= 0) { h[i] = new; return }
        val j = d.indexOf(old); if (j >= 0) d[j] = new
    }
    put(a, "\u0000"); put(b, a); put("\u0000", b)
    Prefs.homeApps = h; Prefs.dockApps = d
}

private fun pullNotifications(ctx: android.content.Context) {
    GlassOverlayService.instance?.let { it.action(NavAction.NOTIFS); return }
    runCatching {
        val sb = ctx.getSystemService("statusbar")
        Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel").invoke(sb)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LauncherRoot(homeEvents: SharedFlow<Unit>, settingsOpen: MutableState<Boolean>) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf<Pair<AppItem, Rect>?>(null) }
    var spotlight by remember { mutableStateOf(false) }
    var settings by settingsOpen

    // wallpaper (debounced so sliders stay smooth)
    LaunchedEffect(Prefs.wallpaper, Prefs.glassBlur, Prefs.glassSaturation) { delay(250); Wallpaper.load(ctx) }

    // camera cut-out → island & status bar geometry
    var cut by remember { mutableStateOf<android.graphics.Rect?>(null) }
    DisposableEffect(view) {
        val r = Runnable { cut = view.rootWindowInsets?.displayCutout?.boundingRectTop?.takeIf { !it.isEmpty } }
        view.post(r); onDispose { view.removeCallbacks(r) }
    }
    val sbInset = with(density) { WindowInsets.statusBarsIgnoringVisibility.getTop(this).toDp() }
    val navInset = with(density) { WindowInsets.navigationBarsIgnoringVisibility.getBottom(this).toDp() }
    val cutCy = cut?.let { with(density) { it.exactCenterY().toDp() } }
    val sbHeight = maxOf(sbInset, (cutCy ?: 0.dp) * 2, 40.dp)
    val fg = if (SystemState.wallpaperDarkTop) Color.White else Color.Black

    val byKey by remember { derivedStateOf { Apps.all.associateBy { it.key } } }
    val home = Prefs.homeApps.mapNotNull { byKey[it] }.filter { it.key !in Prefs.hiddenApps }
    val dock = Prefs.dockApps.mapNotNull { byKey[it] }.take(Prefs.dockCount)
    val widgets = Prefs.clockWidget || Prefs.batteryWidget
    val cap = Prefs.columns * Prefs.rows
    val cap0 = if (widgets) Prefs.columns * (Prefs.rows - 2) else cap
    val pages = buildList {
        add(home.take(cap0))
        home.drop(cap0).chunked(cap).forEach { add(it) }
    }
    val pageCount = pages.size + if (Prefs.appLibrary) 1 else 0
    val pager = rememberPagerState { pageCount }

    val overlay = menu != null || spotlight
    val blur by animateDpAsState(if (overlay) 28.dp else 0.dp, tween(260), label = "blur")

    fun closeAll() { menu = null; spotlight = false; editing = false; selected = null }
    LaunchedEffect(Unit) {
        homeEvents.collect {
            val wasIdle = !overlay && !editing && !settings
            closeAll(); settings = false
            if (wasIdle && pager.currentPage != 0) pager.animateScrollToPage(0)
        }
    }
    BackHandler(enabled = overlay || editing) { closeAll() }

    val onTap: (AppItem, Rect) -> Unit = { a, _ ->
        val s = selected
        if (s == null) selected = a.key else { if (s != a.key) swap(s, a.key); selected = null }
    }
    val onLong: (AppItem, Rect) -> Unit = { a, r -> if (!editing) menu = a to r }
    val onRemove: (AppItem) -> Unit = { a ->
        Prefs.homeApps = Prefs.homeApps - a.key; Prefs.dockApps = Prefs.dockApps - a.key
        Prefs.removedApps = Prefs.removedApps + a.key
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val screenH = with(density) { maxHeight.toPx() }
        Wallpaper.sharp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = Prefs.wallpaperDim)))

        Column(Modifier.fillMaxSize().blur(blur)) {
            if (Prefs.sbEnabled) StatusBar(fg, height = sbHeight.value) else Spacer(Modifier.height(sbHeight))
            HorizontalPager(pager, Modifier.weight(1f), beyondViewportPageCount = 1) { p ->
                if (p < pages.size) {
                    BoxWithConstraints(
                        Modifier.fillMaxSize()
                            .pointerInput(editing) {
                                detectTapGestures(
                                    onTap = { if (editing) { editing = false; selected = null } },
                                    onLongPress = { haptic(view, true); editing = true }
                                )
                            }
                            .pointerInput(Unit) {
                                var startY = 0f; var total = 0f
                                detectVerticalDragGestures(
                                    onDragStart = { startY = it.y; total = 0f },
                                    onDragEnd = {
                                        if (total > 90.dp.toPx()) { if (startY < 70.dp.toPx()) pullNotifications(ctx) else spotlight = true }
                                    },
                                    onVerticalDrag = { _, d -> total += d }
                                )
                            }
                    ) {
                        HomePage(pages[p], p == 0 && widgets, editing, selected, maxHeight / Prefs.rows, onTap, onLong, onRemove)
                    }
                } else AppLibrary()
            }
            Box(Modifier.fillMaxWidth().height(44.dp), contentAlignment = Alignment.Center) {
                PageDots(pageCount, pager.currentPage) { spotlight = true }
            }
            if (Prefs.dockEnabled && dock.isNotEmpty()) Dock(dock, editing, selected, onTap, onLong, onRemove)
            Spacer(Modifier.height(maxOf(navInset, Prefs.navZone.dp) + 10.dp))
        }

        // In-app Dynamic Island when the system-wide overlay is not running
        if (Prefs.islandEnabled && !SystemState.overlayRunning) {
            val scrW = LocalConfiguration.current.screenWidthDp.dp
            val cx = cut?.let { with(density) { it.exactCenterX().toDp() } - scrW / 2 } ?: 0.dp
            val top = (cutCy ?: (sbHeight / 2)) - Prefs.islandHeight.dp / 2 + Prefs.islandY.dp
            Box(Modifier.fillMaxWidth().offset(x = cx + Prefs.islandX.dp, y = top.coerceAtLeast(0.dp)), contentAlignment = Alignment.TopCenter) {
                DynamicIsland(onLongPress = { settings = true })
            }
        }

        // Edit mode buttons
        AnimatedVisibility(editing, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.padding(top = sbHeight + 4.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                Glass(Modifier.height(34.dp).pressable { settings = true; editing = false }, CircleShape) {
                    Txt(tr("Settings", "الإعدادات"), 15f, textColor(), FontWeight.SemiBold, Modifier.align(Alignment.Center).padding(horizontal = 16.dp))
                }
                Spacer(Modifier.weight(1f))
                Glass(Modifier.height(34.dp).pressable { editing = false; selected = null }, CircleShape) {
                    Txt(tr("Done", "تم"), 15f, textColor(), FontWeight.SemiBold, Modifier.align(Alignment.Center).padding(horizontal = 18.dp))
                }
            }
        }

        menu?.let { (a, r) ->
            ContextMenu(a, r, screenH, onDismiss = { menu = null }, onEdit = { menu = null; editing = true })
        }
        AnimatedVisibility(spotlight, enter = fadeIn() + scaleIn(initialScale = 0.96f), exit = fadeOut() + scaleOut(targetScale = 0.96f)) {
            Spotlight(onClose = { spotlight = false }, onOpenSettings = { settings = true })
        }
        AnimatedVisibility(settings, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
            SettingsScreen(onClose = { settings = false })
        }
    }
    LaunchedEffect(pageCount) { if (pager.currentPage >= pageCount) scope.launch { pager.scrollToPage(0) } }
}
