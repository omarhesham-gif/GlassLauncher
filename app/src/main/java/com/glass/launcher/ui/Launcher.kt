package com.glass.launcher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.pager.PagerDefaults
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
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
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

private fun pullQuickSettings(ctx: android.content.Context) {
    GlassOverlayService.instance?.let { it.action(NavAction.QUICK); return }
    runCatching {
        val sb = ctx.getSystemService("statusbar")
        Class.forName("android.app.StatusBarManager").getMethod("expandSettingsPanel").invoke(sb)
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
    LaunchedEffect(settings) { SystemState.launcherSettingsOpen = settings }
    LaunchedEffect(Prefs.sbEnabled, Prefs.navEnabled, SystemState.overlayRunning, SystemState.shadeOpen) {
        com.glass.launcher.MainActivity.refreshSystemBars()
    }

    // Wallpaper (debounced so sliders stay smooth)
    LaunchedEffect(Prefs.wallpaper, Prefs.glassBlur, Prefs.glassSaturation) { delay(220); Wallpaper.load(ctx) }

    // Camera cut-out → island & status bar clearance geometry
    var cut by remember { mutableStateOf<android.graphics.Rect?>(null) }
    DisposableEffect(view) {
        val r = Runnable { cut = view.rootWindowInsets?.displayCutout?.boundingRectTop?.takeIf { !it.isEmpty } }
        view.post(r); onDispose { view.removeCallbacks(r) }
    }
    val sbInset = with(density) { WindowInsets.statusBarsIgnoringVisibility.getTop(this).toDp() }
    val navInset = with(density) { WindowInsets.navigationBarsIgnoringVisibility.getBottom(this).toDp() }
    val cutCy = cut?.let { with(density) { it.exactCenterY().toDp() } }
    val islandBottom = (cutCy ?: (sbInset / 2)) + (Prefs.islandHeight.dp / 2) + Prefs.islandY.dp.coerceAtLeast(0.dp)
    val sbHeight = maxOf(sbInset, islandBottom + 4.dp, 42.dp)
    val fg = when (Prefs.sbColorMode) {
        1 -> Color.White
        2 -> InkDark
        else -> if (SystemState.wallpaperDarkTop) Color.White else InkDark
    }

    val byKey by remember { derivedStateOf { Apps.all.associateBy { it.key } } }
    val home = Prefs.homeApps.mapNotNull { byKey[it] }.filter { it.key !in Prefs.hiddenApps }
    val dock = Prefs.dockApps.mapNotNull { byKey[it] }.take(Prefs.dockCount)
    val widgets = Prefs.clockWidget || Prefs.batteryWidget
    val cap = Prefs.columns * Prefs.rows
    val cap0 = if (widgets) Prefs.columns * (Prefs.rows - 2).coerceAtLeast(1) else cap
    val pages = buildList {
        add(home.take(cap0))
        home.drop(cap0).chunked(cap).forEach { add(it) }
    }
    val pageCount = pages.size + if (Prefs.appLibrary) 1 else 0
    val pager = rememberPagerState { pageCount }
    val pagerFling = PagerDefaults.flingBehavior(
        state = pager,
        snapAnimationSpec = spring(dampingRatio = 0.86f, stiffness = 420f)
    )

    // Smooth progress into App Library (0f on Home pages -> 1f on App Library)
    val appLibProgress by remember(pageCount) {
        derivedStateOf {
            if (!Prefs.appLibrary || pageCount <= 1) 0f
            else {
                val libIdx = pageCount - 1
                val cur = pager.currentPage + pager.currentPageOffsetFraction
                (1f - (libIdx - cur)).coerceIn(0f, 1f)
            }
        }
    }

    // iOS SpringBoard App Launch Zoom & Home-Return Settle Physics
    val launchZoom = remember { Animatable(0f) }
    val wallSettle = remember { Animatable(1f) }
    val gridSettle = remember { Animatable(1f) }
    val iconBounce = remember { Animatable(1f) }

    LaunchedEffect(SystemState.launchTrigger) {
        if (SystemState.launchTrigger == 0L || !Prefs.iosAnimations) return@LaunchedEffect
        launchZoom.snapTo(0f)
        launchZoom.animateTo(1f, tween((190 / Prefs.animSpeed).toInt().coerceAtLeast(90), easing = FastOutSlowInEasing))
        delay(350)
        launchZoom.snapTo(0f)
    }

    LaunchedEffect(SystemState.homeReturnTrigger) {
        if (SystemState.homeReturnTrigger == 0L || !Prefs.iosAnimations) return@LaunchedEffect
        launchZoom.snapTo(0f)
        val stiffScale = Prefs.animSpeed.coerceIn(0.6f, 1.6f)
        launch {
            wallSettle.snapTo(1.075f)
            wallSettle.animateTo(1f, spring(dampingRatio = 0.86f, stiffness = 260f * stiffScale))
        }
        launch {
            gridSettle.snapTo(1.065f)
            gridSettle.animateTo(1f, spring(dampingRatio = 0.80f, stiffness = 330f * stiffScale))
        }
        launch {
            iconBounce.snapTo(0.84f)
            iconBounce.animateTo(1f, spring(dampingRatio = 0.64f, stiffness = 430f * stiffScale))
        }
    }

    val overlay = menu != null || spotlight
    val blur by animateDpAsState(if (overlay) 26.dp else 0.dp, tween(240), label = "blur")

    fun closeAll() { menu = null; spotlight = false; editing = false; selected = null }
    LaunchedEffect(Unit) {
        homeEvents.collect {
            val wasIdle = !overlay && !editing && !settings
            closeAll(); settings = false
            if (wasIdle && pager.currentPage != 0) {
                pager.animateScrollToPage(0, animationSpec = spring(dampingRatio = 0.85f, stiffness = 380f))
            }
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
        val screenW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val screenH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val b = SystemState.launchingBounds
        val origin = if (!b.isEmpty) {
            TransformOrigin((b.center.x / screenW).coerceIn(0.1f, 0.9f), (b.center.y / screenH).coerceIn(0.1f, 0.9f))
        } else TransformOrigin.Center

        val wallScale = wallSettle.value * (1f + 0.04f * launchZoom.value)
        Wallpaper.sharp?.let {
            Image(
                it, null,
                Modifier.fillMaxSize().graphicsLayer { scaleX = wallScale; scaleY = wallScale },
                contentScale = ContentScale.Crop
            )
        }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = Prefs.wallpaperDim + 0.14f * appLibProgress)))

        val combinedScale = gridSettle.value * (1f + 0.09f * launchZoom.value)
        val combinedAlpha = (1f - 0.15f * launchZoom.value).coerceIn(0f, 1f)

        Column(
            Modifier.fillMaxSize()
                .blur(blur)
                .graphicsLayer {
                    scaleX = combinedScale
                    scaleY = combinedScale
                    alpha = combinedAlpha
                    transformOrigin = origin
                }
        ) {
            Box(
                Modifier.fillMaxWidth().height(sbHeight)
                    .pointerInput(Unit) {
                        var startX = 0f; var dy = 0f; var fired = false
                        detectVerticalDragGestures(
                            onDragStart = { startX = it.x; dy = 0f; fired = false },
                            onVerticalDrag = { _, d ->
                                dy += d
                                if (!fired && dy > 28.dp.toPx()) {
                                    fired = true
                                    haptic(view)
                                    if (startX > size.width * 0.64f) pullQuickSettings(ctx)
                                    else pullNotifications(ctx)
                                }
                            }
                        )
                    }
            ) {
                if (Prefs.sbEnabled) StatusBar(fg, height = sbHeight.value, subtleShadow = true)
            }

            HorizontalPager(
                state = pager,
                modifier = Modifier.weight(1f),
                flingBehavior = pagerFling,
                beyondViewportPageCount = 1
            ) { p ->
                val pageOffset = ((pager.currentPage - p) + pager.currentPageOffsetFraction)
                if (p < pages.size) {
                    Box(
                        Modifier.fillMaxSize()
                            .graphicsLayer {
                                val off = kotlin.math.abs(pageOffset).coerceIn(0f, 1f)
                                val s = 1f - 0.03f * off
                                scaleX = s; scaleY = s
                                alpha = 1f - 0.18f * off
                            }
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
                                        if (total > 82.dp.toPx()) {
                                            if (startY < 70.dp.toPx()) pullNotifications(ctx) else spotlight = true
                                        }
                                    },
                                    onVerticalDrag = { _, d -> total += d }
                                )
                            }
                    ) {
                        HomePage(
                            apps = pages[p],
                            withWidgets = p == 0 && widgets,
                            editing = editing,
                            selected = selected,
                            labelColor = if (SystemState.wallpaperDarkTop) Color.White else Color(0xFF111114),
                            returnedKey = SystemState.lastLaunchedKey,
                            returnScale = iconBounce.value,
                            onTap = onTap,
                            onLong = onLong,
                            onRemove = onRemove
                        )
                    }
                } else {
                    Box(
                        Modifier.fillMaxSize().graphicsLayer {
                            val s = 0.94f + 0.06f * appLibProgress
                            scaleX = s; scaleY = s
                            alpha = 0.35f + 0.65f * appLibProgress
                        }
                    ) {
                        AppLibrary()
                    }
                }
            }

            // Search Pill & Dock glide down smoothly when entering App Library (just like iOS)
            val dockVis = (1f - appLibProgress * 1.2f).coerceIn(0f, 1f)
            val dockSlidePx = with(density) { (28.dp * appLibProgress).toPx() }
            Column(
                Modifier.fillMaxWidth().graphicsLayer {
                    alpha = dockVis
                    translationY = dockSlidePx
                },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    PageDots(pageCount, pager.currentPage) { if (dockVis > 0.5f) spotlight = true }
                }
                if (Prefs.dockEnabled && dock.isNotEmpty()) {
                    Dock(
                        apps = dock,
                        editing = editing,
                        selected = selected,
                        returnedKey = SystemState.lastLaunchedKey,
                        returnScale = iconBounce.value,
                        onTap = onTap,
                        onLong = onLong,
                        onRemove = onRemove
                    )
                }
                val extraThreeButtonNav = if (!SystemState.overlayRunning && navInset > 30.dp) navInset else 0.dp
                Spacer(Modifier.height(Prefs.dockBottomMargin.dp + extraThreeButtonNav))
            }
        }

        // In-app Dynamic Island fallback when the system-wide Accessibility overlay is not yet turned on
        if (Prefs.islandEnabled && !SystemState.overlayRunning) {
            val scrW = LocalConfiguration.current.screenWidthDp.dp
            val cx = cut?.let { with(density) { it.exactCenterX().toDp() } - scrW / 2 } ?: 0.dp
            val top = (cutCy ?: (sbInset / 2).coerceAtLeast(18.dp)) - Prefs.islandHeight.dp / 2 - ISLAND_AURA_PAD_DP.dp + Prefs.islandY.dp
            Box(
                Modifier.fillMaxWidth().offset(x = cx + Prefs.islandX.dp, y = top),
                contentAlignment = Alignment.TopCenter
            ) {
                DynamicIsland(onOpenSettings = { settings = true })
            }
        }

        // Edit mode top pills
        AnimatedVisibility(
            editing,
            enter = fadeIn(tween(180)) + scaleIn(spring(0.75f, 450f), 0.85f),
            exit = fadeOut(tween(140)),
            modifier = Modifier.padding(top = sbHeight + 2.dp)
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Glass(Modifier.height(32.dp).pressable { settings = true; editing = false }, CircleShape) {
                    Txt(tr("Settings", "الإعدادات"), 14.5f, textColor(), FontWeight.SemiBold, Modifier.align(Alignment.Center).padding(horizontal = 16.dp))
                }
                Spacer(Modifier.weight(1f))
                Glass(Modifier.height(32.dp).pressable { editing = false; selected = null }, CircleShape) {
                    Txt(tr("Done", "تم"), 14.5f, textColor(), FontWeight.SemiBold, Modifier.align(Alignment.Center).padding(horizontal = 18.dp))
                }
            }
        }

        menu?.let { (a, r) ->
            ContextMenu(
                a, r, screenH,
                onDismiss = { menu = null },
                onEdit = { menu = null; editing = true },
                onSettings = { menu = null; settings = true }
            )
        }
        AnimatedVisibility(
            spotlight,
            enter = fadeIn(tween(200)) + slideInVertically(spring(0.82f, 420f)) { -it / 5 } + scaleIn(spring(0.82f, 420f), 0.95f),
            exit = fadeOut(tween(160)) + slideOutVertically(tween(160)) { -it / 6 } + scaleOut(tween(160), 0.96f)
        ) {
            Spotlight(onClose = { spotlight = false }, onOpenSettings = { settings = true })
        }
        AnimatedVisibility(
            settings,
            enter = slideInVertically(spring(0.86f, 380f)) { it } + fadeIn(tween(180)),
            exit = slideOutVertically(tween(240, easing = FastOutSlowInEasing)) { it } + fadeOut(tween(180))
        ) {
            SettingsScreen(onClose = { settings = false })
        }
    }
    LaunchedEffect(pageCount) { if (pager.currentPage >= pageCount) scope.launch { pager.scrollToPage(0) } }
}
