package com.glass.launcher.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.glass.launcher.MainActivity
import com.glass.launcher.core.Prefs
import com.glass.launcher.core.SystemState
import com.glass.launcher.ui.DynamicIsland
import com.glass.launcher.ui.IslandAnchor
import com.glass.launcher.ui.NavAction
import com.glass.launcher.ui.NavBar
import com.glass.launcher.ui.StatusBar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * System-wide layer: Dynamic Island (locked to physical camera across Portrait & Landscape),
 * transparent iOS status bar (auto-hidden in games & fullscreen), and gesture navigation bar.
 */
class GlassOverlayService : AccessibilityService() {
    companion object {
        var instance: GlassOverlayService? = null
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var wm: WindowManager
    private var dm: DisplayManager? = null
    private val owner = OverlayOwner()
    private var island: ComposeView? = null
    private var status: ComposeView? = null
    private var nav: ComposeView? = null
    private var islandLp: WindowManager.LayoutParams? = null
    private var shrinkJob: Job? = null

    private var islandAnchor by mutableIntStateOf(IslandAnchor.TOP)
    private var lastTargetW: Dp = Dp.Unspecified
    private var lastTargetH: Dp = Dp.Unspecified

    // Cached physical camera cutout geometry from Portrait so fullscreen landscape apps never lose camera lock
    private var portraitCamRatio = 0.5f
    private var portraitCamDepthPx = 0

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) onRotationOrMetricsChanged()
        }
    }

    override fun onServiceConnected() {
        instance = this
        Prefs.init(this)
        SystemState.start(this)
        SystemState.overlayRunning = true
        wm = getSystemService(WindowManager::class.java)
        dm = getSystemService(DisplayManager::class.java)?.also {
            it.registerDisplayListener(displayListener, null)
        }
        owner.start()
        syncRotationAndVisibility()

        scope.launch {
            snapshotFlow { Triple(Prefs.islandEnabled, Prefs.sbOverlayApps && Prefs.sbEnabled, Prefs.navEnabled) }
                .collect { (i, s, n) ->
                    if (s) showStatus() else remove(status).also { status = null }
                    if (i) showIsland() else remove(island).also { island = null }
                    if (n) showNav() else remove(nav).also { nav = null }
                }
        }
        scope.launch {
            snapshotFlow { listOf(Prefs.islandX, Prefs.islandY, Prefs.islandHeight, Prefs.islandWidth, Prefs.islandAutoCutout) }
                .collect { positionIsland() }
        }
        scope.launch {
            snapshotFlow { Prefs.navZone + Prefs.navBottom + Prefs.navStyle }.collect {
                nav?.let { v -> runCatching { wm.updateViewLayout(v, navParams()) } }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        SystemState.systemDarkTheme =
            (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        onRotationOrMetricsChanged()
    }

    private fun currentRotation(): Int =
        runCatching { display?.rotation }.getOrNull()
            ?: @Suppress("DEPRECATION") wm.defaultDisplay.rotation

    private fun syncRotationAndVisibility() {
        val rot = currentRotation()
        SystemState.screenRotation = rot
        islandAnchor = when (rot) {
            Surface.ROTATION_90 -> IslandAnchor.LEFT
            Surface.ROTATION_270 -> IslandAnchor.RIGHT
            Surface.ROTATION_180 -> IslandAnchor.BOTTOM
            else -> IslandAnchor.TOP
        }
        runCatching {
            val metrics = wm.currentWindowMetrics
            val insets = metrics.windowInsets
            SystemState.systemStatusBarVisible = insets.isVisible(WindowInsets.Type.statusBars())
            if (rot == Surface.ROTATION_0) {
                val topCut = insets.displayCutout?.boundingRectTop?.takeIf { !it.isEmpty }
                if (topCut != null && metrics.bounds.width() > 0) {
                    portraitCamRatio = topCut.exactCenterX() / metrics.bounds.width().toFloat()
                    portraitCamDepthPx = topCut.centerY()
                }
            }
        }
    }

    private fun onRotationOrMetricsChanged() {
        syncRotationAndVisibility()
        positionIsland(apply = true)
        status?.let { v -> runCatching { wm.updateViewLayout(v, statusParams()) } }
        nav?.let { v -> runCatching { wm.updateViewLayout(v, navParams()) } }
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        syncRotationAndVisibility()
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val p = e.packageName?.toString() ?: return
        if (p == "com.android.systemui" || p.contains("inputmethod") || p.contains("keyboard") || p.contains("permissioncontroller")) return
        SystemState.updateForeground(this, p)
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        SystemState.overlayRunning = false
        runCatching { dm?.unregisterDisplayListener(displayListener) }
        listOf(island, status, nav).forEach { remove(it) }
        owner.stop(); scope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ actions
    fun action(code: Int) {
        when (code) {
            NavAction.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
            NavAction.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
            NavAction.RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            NavAction.PREV_APP -> scope.launch {
                performGlobalAction(GLOBAL_ACTION_RECENTS); delay(140); performGlobalAction(GLOBAL_ACTION_RECENTS)
            }
            NavAction.LOCK -> performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            NavAction.NOTIFS -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            NavAction.QUICK -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            NavAction.POWER -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
        }
    }

    // ------------------------------------------------------------------ windows
    private fun base(w: Int, h: Int, touchable: Boolean) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
        PixelFormat.TRANSLUCENT
    ).apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }

    private fun compose(content: @androidx.compose.runtime.Composable () -> Unit) = ComposeView(this).apply {
        setViewTreeLifecycleOwner(owner)
        setViewTreeSavedStateRegistryOwner(owner)
        setOnApplyWindowInsetsListener { _, insets ->
            SystemState.systemStatusBarVisible = insets.isVisible(WindowInsets.Type.statusBars())
            insets
        }
        setContent(content)
    }

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    private fun statusHeight(): Int = wm.currentWindowMetrics.windowInsets
        .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top.coerceAtLeast(dp(34f))

    private fun statusParams() =
        base(WindowManager.LayoutParams.MATCH_PARENT, statusHeight(), false).apply { gravity = Gravity.TOP }

    private fun showStatus() {
        if (status != null) return
        status = compose {
            val inLauncher = SystemState.foregroundPkg == packageName
            val hideGame = Prefs.sbHideInGames && SystemState.isForegroundGame
            val hideFull = Prefs.sbHideFullscreen && !inLauncher && !SystemState.systemStatusBarVisible
            val show = !inLauncher && !hideGame && !hideFull
            val alpha by animateFloatAsState(if (show) 1f else 0f, tween(200), label = "sba")

            if (alpha > 0.01f) {
                val bg = when (Prefs.sbOverlayBg) {
                    1 -> Color.Black
                    2 -> Color(0x99000000)
                    else -> Color.Transparent // 100% transparent everywhere by default!
                }
                val fg = when (Prefs.sbColorMode) {
                    1 -> Color.White
                    2 -> Color(0xFF111114)
                    else -> if (Prefs.sbOverlayBg != 0 || SystemState.systemDarkTheme) Color.White else Color(0xFF111114)
                }
                val isLandscape = islandAnchor == IslandAnchor.LEFT || islandAnchor == IslandAnchor.RIGHT
                val hDp = statusHeight() / resources.displayMetrics.density
                Box(Modifier.fillMaxSize().alpha(alpha).background(bg)) {
                    StatusBar(
                        color = fg,
                        height = hDp,
                        centerGapDp = if (isLandscape) 18f else Prefs.islandWidth + 16f,
                        subtleShadow = Prefs.sbOverlayBg == 0
                    )
                }
            }
        }
        wm.addView(status, statusParams())
        island?.let { runCatching { wm.removeView(it); wm.addView(it, islandLp) } } // keep island on top
    }

    private fun showIsland() {
        if (island != null) return
        val side = islandAnchor == IslandAnchor.LEFT || islandAnchor == IslandAnchor.RIGHT
        val initW = if (side) dp(Prefs.islandHeight) else dp(Prefs.islandWidth)
        val initH = if (side) dp(Prefs.islandWidth) else dp(Prefs.islandHeight)
        val lp = base(initW, initH, true)
        islandLp = lp
        island = compose {
            val naturalDir = LocalLayoutDirection.current
            // Force physical LTR on outer frame so Left/Right camera edges never flip in Arabic RTL
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                val align = when (islandAnchor) {
                    IslandAnchor.LEFT -> Alignment.CenterStart
                    IslandAnchor.RIGHT -> Alignment.CenterEnd
                    IslandAnchor.BOTTOM -> Alignment.BottomCenter
                    else -> Alignment.TopCenter
                }
                Box(Modifier.fillMaxSize(), contentAlignment = align) {
                    CompositionLocalProvider(LocalLayoutDirection provides naturalDir) {
                        DynamicIsland(
                            anchor = islandAnchor,
                            onTarget = ::resizeIsland,
                            onGlobalAction = ::action,
                            onOpenSettings = {
                                startActivity(
                                    Intent(this@GlassOverlayService, MainActivity::class.java)
                                        .putExtra("settings", true)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        )
                    }
                }
            }
        }
        positionIsland(apply = false)
        wm.addView(island, lp)
    }

    /** Locks the Dynamic Island window directly over the physical punch-hole camera in all 4 rotations. */
    private fun positionIsland(apply: Boolean = true) {
        val lp = islandLp ?: return
        val metrics = wm.currentWindowMetrics
        val sw = metrics.bounds.width().coerceAtLeast(1)
        val sh = metrics.bounds.height().coerceAtLeast(1)
        val cutout = metrics.windowInsets.displayCutout
        val baseThickness = dp(Prefs.islandHeight)

        if (portraitCamDepthPx <= 0) portraitCamDepthPx = statusHeight() / 2

        val rect = if (Prefs.islandAutoCutout && cutout != null) {
            when (islandAnchor) {
                IslandAnchor.LEFT -> cutout.boundingRectLeft.takeIf { !it.isEmpty }
                IslandAnchor.RIGHT -> cutout.boundingRectRight.takeIf { !it.isEmpty }
                IslandAnchor.BOTTOM -> cutout.boundingRectBottom.takeIf { !it.isEmpty }
                else -> cutout.boundingRectTop.takeIf { !it.isEmpty }
            } ?: cutout.boundingRects.firstOrNull()?.takeIf { !it.isEmpty }
        } else null

        if (islandAnchor == IslandAnchor.TOP && rect != null) {
            portraitCamRatio = rect.exactCenterX() / sw.toFloat()
            portraitCamDepthPx = rect.centerY()
        }

        when (islandAnchor) {
            IslandAnchor.LEFT -> {
                val camX = rect?.centerX() ?: portraitCamDepthPx
                val camY = rect?.centerY() ?: ((1f - portraitCamRatio) * sh).toInt()
                lp.gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
                lp.x = (camX - baseThickness / 2 + dp(Prefs.islandY)).coerceAtLeast(0)
                lp.y = (camY - sh / 2) + dp(Prefs.islandX)
            }
            IslandAnchor.RIGHT -> {
                val camX = rect?.centerX() ?: (sw - portraitCamDepthPx)
                val camY = rect?.centerY() ?: (portraitCamRatio * sh).toInt()
                lp.gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
                lp.x = ((sw - camX) - baseThickness / 2 + dp(Prefs.islandY)).coerceAtLeast(0)
                lp.y = (camY - sh / 2) - dp(Prefs.islandX)
            }
            IslandAnchor.BOTTOM -> {
                val camX = rect?.centerX() ?: ((1f - portraitCamRatio) * sw).toInt()
                val camY = rect?.centerY() ?: (sh - portraitCamDepthPx)
                lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                lp.x = (camX - sw / 2) - dp(Prefs.islandX)
                lp.y = ((sh - camY) - baseThickness / 2 + dp(Prefs.islandY)).coerceAtLeast(0)
            }
            else -> {
                val camX = rect?.centerX() ?: (portraitCamRatio * sw).toInt()
                val camY = rect?.centerY() ?: portraitCamDepthPx
                lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                lp.x = (camX - sw / 2) + dp(Prefs.islandX)
                lp.y = (camY - baseThickness / 2 + dp(Prefs.islandY)).coerceAtLeast(0)
            }
        }

        if (lastTargetW != Dp.Unspecified && lastTargetH != Dp.Unspecified) {
            lp.width = dp(lastTargetW.value) + dp(8f)
            lp.height = dp(lastTargetH.value) + dp(8f)
        }
        if (apply) island?.let { runCatching { wm.updateViewLayout(it, lp) } }
    }

    /** Grow the window immediately, shrink after the spring animation finishes. */
    private fun resizeIsland(w: Dp, h: Dp) {
        val lp = islandLp ?: return
        lastTargetW = w; lastTargetH = h
        val pad = dp(8f) // breathing room for elastic touch bounce
        val tw = dp(w.value) + pad
        val th = dp(h.value) + pad
        shrinkJob?.cancel()
        if (tw >= lp.width || th >= lp.height) {
            lp.width = maxOf(tw, lp.width)
            lp.height = maxOf(th, lp.height)
            island?.let { runCatching { wm.updateViewLayout(it, lp) } }
        }
        shrinkJob = scope.launch {
            delay(620)
            lp.width = tw
            lp.height = th
            island?.let { runCatching { wm.updateViewLayout(it, lp) } }
        }
    }

    private fun navParams() = base(
        WindowManager.LayoutParams.MATCH_PARENT,
        dp(if (Prefs.navStyle == 2) 48f + Prefs.navBottom else Prefs.navZone + Prefs.navBottom), true
    ).apply { gravity = Gravity.BOTTOM }

    private fun showNav() {
        if (nav != null) return
        nav = compose {
            val inLauncher = SystemState.foregroundPkg == packageName
            val dimInGame = SystemState.isForegroundGame && !inLauncher
            val alpha by animateFloatAsState(if (dimInGame) 0.35f else 1f, tween(250), label = "nava")
            Box(Modifier.fillMaxSize().alpha(alpha)) {
                NavBar(onAction = ::action, lightBackground = inLauncher && !SystemState.wallpaperDarkTop)
            }
        }
        wm.addView(nav, navParams())
    }

    private fun remove(v: View?) { v?.let { runCatching { wm.removeView(it) } } }
}

class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val ssc = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = ssc.savedStateRegistry
    fun start() { ssc.performRestore(null); registry.currentState = Lifecycle.State.RESUMED }
    fun stop() { registry.currentState = Lifecycle.State.DESTROYED }
}
