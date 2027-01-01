package com.glass.launcher.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.SystemClock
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
import com.glass.launcher.ui.InkDark
import com.glass.launcher.ui.IslandAnchor
import com.glass.launcher.ui.IslandBezelPad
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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardened system-wide overlay layer:
 * - Zero-jitter Dynamic Island locked to physical camera across all 4 rotations (pass-through when hidden).
 * - Smart transparent iOS Status Bar (auto dark/light, auto-hidden on Lock Screen, Notification Shade, Games & Fullscreen).
 * - Smart centered Navigation Bar (leaves bottom-left/right app corners 100% unblocked, slims when keyboard is open).
 */
class GlassOverlayService : AccessibilityService() {
    companion object {
        var instance: GlassOverlayService? = null
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val sampleExec = Executors.newSingleThreadExecutor()
    private val samplingInFlight = AtomicBoolean(false)
    private var lastSampleUptime = 0L
    private var sampleJob: Job? = null
    private var settleSampleJob: Job? = null

    private lateinit var wm: WindowManager
    private var dm: DisplayManager? = null
    private val owner = OverlayOwner()
    private var island: ComposeView? = null
    private var status: ComposeView? = null
    private var nav: ComposeView? = null
    private var islandLp: WindowManager.LayoutParams? = null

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
        Prefs.ensureSbPartition()
        SystemState.start(this)
        SystemState.overlayRunning = true
        wm = getSystemService(WindowManager::class.java)
        dm = getSystemService(DisplayManager::class.java)?.also {
            runCatching { it.registerDisplayListener(displayListener, null) }
        }
        owner.start()
        syncRotationAndVisibility()

        scope.launch {
            snapshotFlow { Triple(Prefs.islandEnabled, Prefs.sbOverlayApps && Prefs.sbEnabled, Prefs.navEnabled) }
                .collect { (i, s, n) ->
                    if (s) showStatus() else safeRemove(status).also { status = null }
                    if (i) showIsland() else safeRemove(island).also { island = null }
                    if (n) showNav() else safeRemove(nav).also { nav = null }
                }
        }
        scope.launch {
            snapshotFlow { listOf(Prefs.islandX, Prefs.islandY, Prefs.islandHeight, Prefs.islandWidth, Prefs.islandAutoCutout) }
                .collect { positionIsland() }
        }
        scope.launch {
            snapshotFlow {
                listOf(
                    Prefs.navWidth,
                    Prefs.navZone,
                    Prefs.navBottom,
                    Prefs.navStyle.toFloat(),
                    if (SystemState.imeOpen) 1f else 0f,
                    if (SystemState.keyguardLocked) 1f else 0f
                )
            }.collect {
                nav?.let { v -> safeUpdate(v, navParams()) }
            }
        }
        scope.launch {
            snapshotFlow {
                val camOrMic = (Prefs.islandCamLed && SystemState.cameraInUse) || (Prefs.islandMicLed && SystemState.micInUse)
                val hidden = SystemState.keyguardLocked || SystemState.shadeOpen ||
                    (Prefs.islandHideInGames && SystemState.isForegroundGame && !camOrMic) ||
                    (!Prefs.islandIdle && !camOrMic && SystemState.media?.playing != true && SystemState.timerTotalSec <= 0 && !SystemState.torchOn && SystemState.flash == null)
                hidden
            }.collect { untouchable ->
                val lp = islandLp ?: return@collect
                val wantFlags = baseFlags(touchable = !untouchable)
                if (lp.flags != wantFlags) {
                    lp.flags = wantFlags
                    island?.let { v -> safeUpdate(v, lp) }
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        SystemState.systemDarkTheme =
            (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        onRotationOrMetricsChanged()
        scheduleLuminanceSample(320L)
    }

    private fun currentRotation(): Int =
        runCatching { display?.rotation }.getOrNull()
            ?: @Suppress("DEPRECATION") wm.defaultDisplay.rotation

    private fun syncRotationAndVisibility() {
        val rot = currentRotation()
        SystemState.screenRotation = rot
        SystemState.refreshKeyguard(this)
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
            val wasIme = SystemState.imeOpen
            SystemState.imeOpen = insets.isVisible(WindowInsets.Type.ime())
            if (wasIme != SystemState.imeOpen) scheduleLuminanceSample(220L)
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
        status?.let { v -> safeUpdate(v, statusParams()) }
        nav?.let { v -> safeUpdate(v, navParams()) }
    }

    private fun refreshWindowLayers() {
        runCatching {
            val winList = windows ?: return
            if (winList.isEmpty()) return
            val metrics = wm.currentWindowMetrics
            val sw = metrics.bounds.width().coerceAtLeast(1)
            val sh = metrics.bounds.height().coerceAtLeast(1)
            val r = android.graphics.Rect()
            var maxAppLayer = -1
            var hasIme = false
            for (w in winList) {
                when (w.type) {
                    android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION -> {
                        if (w.layer > maxAppLayer) maxAppLayer = w.layer
                    }
                    android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD -> {
                        w.getBoundsInScreen(r)
                        if (r.height() > dp(60f)) hasIme = true
                    }
                }
            }
            var fullSystemAboveApp = false
            for (w in winList) {
                if (w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM && w.layer > maxAppLayer) {
                    w.getBoundsInScreen(r)
                    if (r.width() >= (sw * 0.75f).toInt() && r.height() >= (sh * 0.70f).toInt()) {
                        fullSystemAboveApp = true
                        break
                    }
                }
            }
            SystemState.shadeOpen = fullSystemAboveApp
            if (hasIme != SystemState.imeOpen) {
                SystemState.imeOpen = hasIme
                scheduleLuminanceSample(200L)
            }
        }
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                syncRotationAndVisibility()
                refreshWindowLayers()
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                syncRotationAndVisibility()
                refreshWindowLayers()
                val p = e.packageName?.toString() ?: return
                if (p == "com.android.systemui" || p.contains("inputmethod") || p.contains("keyboard") || p.contains("permissioncontroller")) {
                    scheduleLuminanceSample(220L)
                    return
                }
                SystemState.updateForeground(this, p)
                refreshWindowLayers()
                if (p != packageName) {
                    scheduleLuminanceSample(140L, withSettleFollowUp = true)
                }
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (SystemState.foregroundPkg != packageName && !SystemState.shadeOpen && !SystemState.keyguardLocked) {
                    scheduleLuminanceSample(220L)
                }
            }
        }
    }

    // ------------------------------------------------------------------ Smart Luminance Sampler
    private fun needsSmartSampling(): Boolean {
        if (SystemState.foregroundPkg == packageName || SystemState.keyguardLocked || SystemState.shadeOpen) return false
        val needSb = Prefs.sbEnabled && Prefs.sbOverlayApps && Prefs.sbColorMode == 0 && Prefs.sbOverlayBg == 0 &&
            !(Prefs.sbHideInGames && SystemState.isForegroundGame)
        val needNav = Prefs.navEnabled && Prefs.navColor == 0
        return needSb || needNav
    }

    private fun scheduleLuminanceSample(delayMs: Long, withSettleFollowUp: Boolean = false) {
        if (!needsSmartSampling()) return
        sampleJob?.cancel()
        sampleJob = scope.launch {
            delay(delayMs)
            val now = SystemClock.uptimeMillis()
            val waitMore = (480L - (now - lastSampleUptime)).coerceAtLeast(0L)
            if (waitMore > 0L) delay(waitMore)
            captureAndMeasureLuminance()
        }
        if (withSettleFollowUp) {
            settleSampleJob?.cancel()
            settleSampleJob = scope.launch {
                delay(700L)
                val now = SystemClock.uptimeMillis()
                val waitMore = (480L - (now - lastSampleUptime)).coerceAtLeast(0L)
                if (waitMore > 0L) delay(waitMore)
                captureAndMeasureLuminance()
            }
        }
    }

    private fun captureAndMeasureLuminance() {
        if (!needsSmartSampling()) return
        if (!samplingInFlight.compareAndSet(false, true)) return
        lastSampleUptime = SystemClock.uptimeMillis()
        val sbH = statusHeight()
        val navSkipAbovePx = dp(Prefs.navBottom + Prefs.navThickness + 8f)
        val navLevelPx = dp(Prefs.navBottom + 2f)
        val isPortrait = islandAnchor == IslandAnchor.TOP || islandAnchor == IslandAnchor.BOTTOM

        runCatching {
            takeScreenshot(Display.DEFAULT_DISPLAY, sampleExec, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    var hw: Bitmap? = null
                    var sw: Bitmap? = null
                    val hb = screenshot.hardwareBuffer
                    try {
                        hw = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                        sw = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        if (sw != null && sw.width >= 16 && sw.height >= 32) {
                            val topLum = measureTopMedian(sw, sbH, isPortrait)
                            val botLum = measureBottomMedian(sw, navSkipAbovePx, navLevelPx)
                            scope.launch { SystemState.applyAppLuminance(topLum, botLum) }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        runCatching { sw?.recycle() }
                        runCatching { hw?.recycle() }
                        runCatching { hb.close() }
                        samplingInFlight.set(false)
                    }
                }

                override fun onFailure(errorCode: Int) {
                    samplingInFlight.set(false)
                }
            })
        }.onFailure {
            samplingInFlight.set(false)
        }
    }

    private fun pixelLum(p: Int): Float =
        (0.2126f * (p shr 16 and 255) + 0.7152f * (p shr 8 and 255) + 0.0722f * (p and 255)) / 255f

    private fun measureTopMedian(b: Bitmap, sbH: Int, skipCenterIsland: Boolean): Float {
        val w = b.width
        val h = sbH.coerceIn(6, (b.height * 0.08f).toInt().coerceAtLeast(8))
        val ys = intArrayOf((h * 0.24f).toInt(), (h * 0.52f).toInt(), (h * 0.80f).toInt())
        val vals = FloatArray(54)
        var n = 0
        for (y in ys) {
            val yy = y.coerceIn(0, b.height - 1)
            if (skipCenterIsland) {
                for (i in 0 until 9) {
                    val xL = ((w * (0.05f + 0.27f * i / 8f)).toInt()).coerceIn(0, w - 1)
                    val xR = ((w * (0.68f + 0.27f * i / 8f)).toInt()).coerceIn(0, w - 1)
                    vals[n++] = pixelLum(b.getPixel(xL, yy))
                    vals[n++] = pixelLum(b.getPixel(xR, yy))
                }
            } else {
                for (i in 0 until 18) {
                    val x = ((w * (0.08f + 0.84f * i / 17f)).toInt()).coerceIn(0, w - 1)
                    vals[n++] = pixelLum(b.getPixel(x, yy))
                }
            }
        }
        if (n == 0) return -1f
        vals.sort(0, n)
        return vals[n / 2]
    }

    private fun measureBottomMedian(b: Bitmap, abovePillPx: Int, pillLevelPx: Int): Float {
        val w = b.width
        val h = b.height
        val vals = FloatArray(45)
        var n = 0
        val yAbove = (h - abovePillPx.coerceAtLeast(8)).coerceIn(0, h - 1)
        for (i in 0 until 21) {
            val x = ((w * (0.08f + 0.84f * i / 20f)).toInt()).coerceIn(0, w - 1)
            vals[n++] = pixelLum(b.getPixel(x, yAbove))
        }
        val ySide = (h - pillLevelPx.coerceAtLeast(3)).coerceIn(0, h - 1)
        for (i in 0 until 12) {
            val frac = i / 11f
            val xL = ((w * (0.05f + 0.22f * frac)).toInt()).coerceIn(0, w - 1)
            val xR = ((w * (0.73f + 0.22f * frac)).toInt()).coerceIn(0, w - 1)
            vals[n++] = pixelLum(b.getPixel(xL, ySide))
            vals[n++] = pixelLum(b.getPixel(xR, ySide))
        }
        if (n == 0) return -1f
        vals.sort(0, n)
        return vals[n / 2]
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        SystemState.overlayRunning = false
        runCatching { dm?.unregisterDisplayListener(displayListener) }
        listOf(island, status, nav).forEach { safeRemove(it) }
        owner.stop()
        scope.cancel()
        runCatching { sampleExec.shutdownNow() }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ actions
    fun action(code: Int) {
        when (code) {
            NavAction.HOME -> {
                SystemState.shadeOpen = false
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
            NavAction.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
            NavAction.RECENTS -> {
                SystemState.shadeOpen = false
                performGlobalAction(GLOBAL_ACTION_RECENTS)
            }
            NavAction.PREV_APP -> scope.launch {
                SystemState.shadeOpen = false
                performGlobalAction(GLOBAL_ACTION_RECENTS); delay(140); performGlobalAction(GLOBAL_ACTION_RECENTS)
            }
            NavAction.LOCK -> performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            NavAction.NOTIFS -> {
                SystemState.shadeOpen = true
                performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            }
            NavAction.QUICK -> {
                SystemState.shadeOpen = true
                performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            }
            NavAction.POWER -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
        }
    }

    // ------------------------------------------------------------------ safe WindowManager helpers
    private fun baseFlags(touchable: Boolean): Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)

    private fun base(w: Int, h: Int, touchable: Boolean) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        baseFlags(touchable),
        PixelFormat.TRANSLUCENT
    ).apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }

    private fun safeAdd(v: View?, lp: WindowManager.LayoutParams) {
        if (v == null || v.isAttachedToWindow) return
        runCatching { wm.addView(v, lp) }
    }

    private fun safeUpdate(v: View?, lp: WindowManager.LayoutParams) {
        if (v == null || !v.isAttachedToWindow) return
        runCatching { wm.updateViewLayout(v, lp) }
    }

    private fun safeRemove(v: View?) {
        if (v == null) return
        runCatching { if (v.isAttachedToWindow) wm.removeView(v) }
    }

    private fun compose(content: @androidx.compose.runtime.Composable () -> Unit) = ComposeView(this).apply {
        setViewTreeLifecycleOwner(owner)
        setViewTreeSavedStateRegistryOwner(owner)
        setOnApplyWindowInsetsListener { _, insets ->
            SystemState.systemStatusBarVisible = insets.isVisible(WindowInsets.Type.statusBars())
            val nowIme = insets.isVisible(WindowInsets.Type.ime())
            if (nowIme != SystemState.imeOpen) {
                SystemState.imeOpen = nowIme
                scheduleLuminanceSample(200L)
            }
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
            val hideSystemOverlay = SystemState.keyguardLocked || SystemState.shadeOpen
            val show = !inLauncher && !hideGame && !hideFull && !hideSystemOverlay
            val alpha by animateFloatAsState(if (show) 1f else 0f, tween(180), label = "sba")

            if (alpha > 0.01f) {
                val bg = when (Prefs.sbOverlayBg) {
                    1 -> Color.Black
                    2 -> Color(0x99000000)
                    else -> Color.Transparent
                }
                val fg = when (Prefs.sbColorMode) {
                    1 -> Color.White
                    2 -> InkDark
                    else -> {
                        if (Prefs.sbOverlayBg != 0) Color.White
                        else if (SystemState.appTopLight) InkDark else Color.White
                    }
                }
                val isLandscape = islandAnchor == IslandAnchor.LEFT || islandAnchor == IslandAnchor.RIGHT
                val hDp = statusHeight() / resources.displayMetrics.density
                Box(Modifier.fillMaxSize().alpha(alpha).background(bg)) {
                    StatusBar(
                        color = fg,
                        height = hDp,
                        centerGapDp = if (isLandscape) 18f else Prefs.islandWidth + Prefs.sbIslandGap,
                        subtleShadow = Prefs.sbOverlayBg == 0
                    )
                }
            }
        }
        safeAdd(status, statusParams())
        // Keep Dynamic Island above Status Bar
        island?.let { v -> islandLp?.let { lp -> safeRemove(v); safeAdd(v, lp) } }
    }

    private fun showIsland() {
        if (island != null) return
        val side = islandAnchor == IslandAnchor.LEFT || islandAnchor == IslandAnchor.RIGHT
        val bezel = IslandBezelPad.value
        val initW = if (side) dp(Prefs.islandHeight + bezel + 4f) else dp(Prefs.islandWidth + 8f)
        val initH = if (side) dp(Prefs.islandWidth + 8f) else dp(Prefs.islandHeight + bezel + 4f)
        val lp = base(initW, initH, true)
        islandLp = lp
        island = compose {
            val naturalDir = LocalLayoutDirection.current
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
                            onWindowBounds = ::syncIslandWindow,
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
        safeAdd(island, lp)
    }

    private fun positionIsland(apply: Boolean = true) {
        val lp = islandLp ?: return
        val metrics = wm.currentWindowMetrics
        val sw = metrics.bounds.width().coerceAtLeast(1)
        val sh = metrics.bounds.height().coerceAtLeast(1)
        val cutout = metrics.windowInsets.displayCutout
        val baseThickness = dp(Prefs.islandHeight)
        val bezelPx = dp(IslandBezelPad.value)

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

        // Subtract constant bezelPx so the capsule inside DynamicIsland sits at exact camera coordinates
        // while leaving bezelPx + spreadPx of unclipped canvas for the diffused Gaussian light bloom!
        when (islandAnchor) {
            IslandAnchor.LEFT -> {
                val camX = rect?.centerX() ?: portraitCamDepthPx
                val camY = rect?.centerY() ?: ((1f - portraitCamRatio) * sh).toInt()
                lp.gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
                lp.x = camX - baseThickness / 2 - bezelPx + dp(Prefs.islandY)
                lp.y = (camY - sh / 2) + dp(Prefs.islandX)
            }
            IslandAnchor.RIGHT -> {
                val camX = rect?.centerX() ?: (sw - portraitCamDepthPx)
                val camY = rect?.centerY() ?: (portraitCamRatio * sh).toInt()
                lp.gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
                lp.x = (sw - camX) - baseThickness / 2 - bezelPx + dp(Prefs.islandY)
                lp.y = (camY - sh / 2) - dp(Prefs.islandX)
            }
            IslandAnchor.BOTTOM -> {
                val camX = rect?.centerX() ?: ((1f - portraitCamRatio) * sw).toInt()
                val camY = rect?.centerY() ?: (sh - portraitCamDepthPx)
                lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                lp.x = (camX - sw / 2) - dp(Prefs.islandX)
                lp.y = (sh - camY) - baseThickness / 2 - bezelPx + dp(Prefs.islandY)
            }
            else -> {
                val camX = rect?.centerX() ?: (portraitCamRatio * sw).toInt()
                val camY = rect?.centerY() ?: portraitCamDepthPx
                lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                lp.x = (camX - sw / 2) + dp(Prefs.islandX)
                lp.y = camY - baseThickness / 2 - bezelPx + dp(Prefs.islandY)
            }
        }

        if (lastTargetW != Dp.Unspecified && lastTargetH != Dp.Unspecified) {
            lp.width = dp(lastTargetW.value)
            lp.height = dp(lastTargetH.value)
        }
        if (apply) safeUpdate(island, lp)
    }

    /**
     * Synchronizes overlay window size without jitter:
     * - Expands immediately (frame 0) for unclipped Gaussian light diffusion.
     * - Shrinks back to compact pill bounds once [settled] (light decay complete).
     */
    private fun syncIslandWindow(w: Dp, h: Dp, settled: Boolean) {
        val lp = islandLp ?: return
        lastTargetW = w; lastTargetH = h
        val tw = dp(w.value)
        val th = dp(h.value)
        if (tw > lp.width || th > lp.height) {
            lp.width = maxOf(tw, lp.width)
            lp.height = maxOf(th, lp.height)
            safeUpdate(island, lp)
        } else if (settled && (lp.width != tw || lp.height != th)) {
            lp.width = tw
            lp.height = th
            safeUpdate(island, lp)
        }
    }

    /**
     * Centered bottom gesture window: leaves left & right bottom app corners 100% unblocked,
     * slims touch height when the keyboard (IME) is open, and disables touches on the Lock Screen.
     */
    private fun navParams(): WindowManager.LayoutParams {
        val screenW = wm.currentWindowMetrics.bounds.width().coerceAtLeast(dp(320f))
        val desiredW = dp(if (Prefs.navStyle == 2) Prefs.navWidth + 116f else Prefs.navWidth + 76f)
            .coerceAtMost(screenW)
        val effZone = if (SystemState.imeOpen && Prefs.navStyle != 2) {
            (Prefs.navZone * 0.68f).coerceAtLeast(13f)
        } else Prefs.navZone
        val desiredH = dp(if (Prefs.navStyle == 2) 48f + Prefs.navBottom else effZone + Prefs.navBottom)
        return base(desiredW, desiredH, touchable = !SystemState.keyguardLocked).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        }
    }

    private fun showNav() {
        if (nav != null) return
        nav = compose {
            val inLauncher = SystemState.foregroundPkg == packageName
            val hideOnLock = SystemState.keyguardLocked
            val dimInGame = SystemState.isForegroundGame && !inLauncher
            val targetAlpha = when {
                hideOnLock -> 0f
                dimInGame -> 0.35f
                else -> 1f
            }
            val alpha by animateFloatAsState(targetAlpha, tween(200), label = "nava")
            if (alpha > 0.01f) {
                val isSettingsLight = Prefs.themeMode == 1 || (Prefs.themeMode == 0 && !SystemState.systemDarkTheme)
                val lightBg = when {
                    inLauncher && SystemState.launcherSettingsOpen -> isSettingsLight
                    inLauncher -> !SystemState.wallpaperDarkBottom
                    else -> SystemState.appBottomLight
                }
                Box(Modifier.fillMaxSize().alpha(alpha)) {
                    NavBar(onAction = ::action, lightBackground = lightBg)
                }
            }
        }
        safeAdd(nav, navParams())
    }
}

class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val ssc = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = ssc.savedStateRegistry
    fun start() { ssc.performRestore(null); registry.currentState = Lifecycle.State.RESUMED }
    fun stop() { registry.currentState = Lifecycle.State.DESTROYED }
}
