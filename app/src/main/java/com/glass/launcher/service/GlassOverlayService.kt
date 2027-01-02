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
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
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
import kotlin.math.abs
import com.glass.launcher.ui.ISLAND_AURA_PAD_DP
import com.glass.launcher.ui.InkDark
import com.glass.launcher.ui.IslandAnchor
import com.glass.launcher.ui.IslandAuraOverlay
import com.glass.launcher.ui.IslandCapsuleOverlay
import com.glass.launcher.ui.NavAction
import com.glass.launcher.ui.NavBar
import com.glass.launcher.ui.StatusBar
import kotlinx.coroutines.CoroutineExceptionHandler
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
 * System-wide overlay layer:
 * - Two-layer stationary Dynamic Island:
 *     1) Passive untouchable fixed-size Aura window (renders diffused app-colored Gaussian bloom)
 *     2) Stationary fixed-size Capsule window (0 resizing, 0 movement, visible on Lock Screen too!)
 * - Smart transparent iOS Status Bar (auto dark/light, hidden in games/fullscreen/shade)
 * - Smart centered Navigation Bar (visible on Lock Screen too, corner pass-through, velocity gestures)
 */
class GlassOverlayService : AccessibilityService() {
    companion object {
        var instance: GlassOverlayService? = null
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, _ -> })
    private val sampleExec = Executors.newSingleThreadExecutor()
    private val samplingInFlight = AtomicBoolean(false)
    private var lastSampleUptime = 0L
    private var sampleJob: Job? = null
    private var settleSampleJob: Job? = null

    private lateinit var wm: WindowManager
    private var dm: DisplayManager? = null
    private val owner = OverlayOwner()

    private var islandAura: ComposeView? = null
    private var islandAuraLp: WindowManager.LayoutParams? = null
    private var island: ComposeView? = null
    private var islandLp: WindowManager.LayoutParams? = null
    private var status: ComposeView? = null
    private var nav: ComposeView? = null

    private var islandAnchor by mutableIntStateOf(IslandAnchor.TOP)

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
                    if (i) showIsland() else {
                        safeRemove(island); island = null
                        safeRemove(islandAura); islandAura = null
                    }
                    if (n) showNav() else safeRemove(nav).also { nav = null }
                }
        }
        scope.launch {
            // Only repositions when user edits size/offset sliders or toggles auto-cutout (NEVER during glows/taps!)
            snapshotFlow { listOf(Prefs.islandX, Prefs.islandY, Prefs.islandHeight, Prefs.islandWidth, if (Prefs.islandAutoCutout) 1f else 0f) }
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
                    if (isOnLockScreenFace()) 1f else 0f
                )
            }.collect {
                nav?.let { v -> safeUpdate(v, navParams()) }
            }
        }
        scope.launch {
            snapshotFlow { SystemState.screenInteractive }.collect { on ->
                if (on) scheduleLuminanceSample(250L)
            }
        }
        scope.launch {
            snapshotFlow {
                val camOrMic = (Prefs.islandCamLed && SystemState.cameraInUse) || (Prefs.islandMicLed && SystemState.micInUse)
                val hiddenInGame = !SystemState.keyguardLocked && Prefs.islandHideInGames && SystemState.isForegroundGame && !camOrMic
                val hiddenWhenIdle = !Prefs.islandIdle && !camOrMic && SystemState.media?.playing != true && SystemState.flash == null
                hiddenInGame || hiddenWhenIdle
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
                    AccessibilityWindowInfo.TYPE_APPLICATION -> {
                        if (w.layer > maxAppLayer) maxAppLayer = w.layer
                    }
                    AccessibilityWindowInfo.TYPE_INPUT_METHOD -> {
                        w.getBoundsInScreen(r)
                        if (r.height() > dp(60f)) hasIme = true
                    }
                }
            }
            var fullSystemAboveApp = false
            for (w in winList) {
                if (w.type == AccessibilityWindowInfo.TYPE_SYSTEM && w.layer > maxAppLayer) {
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
                if (SystemState.keyguardLocked) scheduleLuminanceSample(240L)
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                syncRotationAndVisibility()
                refreshWindowLayers()
                val p = e.packageName?.toString() ?: return
                if (p == "com.android.systemui" || p.contains("inputmethod") || p.contains("keyboard") || p.contains("permissioncontroller")) {
                    scheduleLuminanceSample(180L)
                    return
                }
                val changedPkg = p != SystemState.foregroundPkg
                SystemState.updateForeground(this, p)
                refreshWindowLayers()
                if (p != packageName) {
                    scheduleLuminanceSample(if (changedPkg) 55L else 120L, withSettleFollowUp = true, urgent = changedPkg)
                }
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if ((SystemState.foregroundPkg != packageName || SystemState.keyguardLocked) && SystemState.screenInteractive) {
                    scheduleLuminanceSample(200L)
                }
            }
        }
    }

    // ------------------------------------------------------------------ Smart Luminance & Seamless Backdrop Sampler
    private fun needsSmartSampling(): Boolean {
        if (!SystemState.screenInteractive) return false
        // On Lock Screen we sample bottom luminance so NavBar adapts to Lock Screen wallpaper too!
        if (SystemState.foregroundPkg == packageName && !SystemState.keyguardLocked) return false
        val needSb = !SystemState.keyguardLocked && !SystemState.shadeOpen &&
            Prefs.sbEnabled && Prefs.sbOverlayApps &&
            (Prefs.sbColorMode == 0 || (Prefs.sbOverlayBg == 0 && Prefs.sbHideSystemIcons)) &&
            !(Prefs.sbHideInGames && SystemState.isForegroundGame)
        val needNav = Prefs.navEnabled && Prefs.navColor == 0
        return needSb || needNav
    }

    private fun scheduleLuminanceSample(
        delayMs: Long,
        withSettleFollowUp: Boolean = false,
        urgent: Boolean = false,
    ) {
        if (!needsSmartSampling()) return
        sampleJob?.cancel()
        sampleJob = scope.launch {
            delay(delayMs)
            val minGap = if (urgent) 110L else 380L
            val now = SystemClock.uptimeMillis()
            val waitMore = (minGap - (now - lastSampleUptime)).coerceAtLeast(0L)
            if (waitMore > 0L) delay(waitMore)
            captureAndMeasureLuminance()
        }
        if (withSettleFollowUp) {
            settleSampleJob?.cancel()
            settleSampleJob = scope.launch {
                delay(380L)
                val now = SystemClock.uptimeMillis()
                val waitMore = (240L - (now - lastSampleUptime)).coerceAtLeast(0L)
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
                            val top = measureTopBackdrop(sw, sbH)
                            val botLum = measureBottomMedian(sw, navSkipAbovePx, navLevelPx)
                            scope.launch {
                                SystemState.applyAppLuminance(
                                    topLum = top.lum,
                                    bottomLum = botLum,
                                    topLeftArgb = top.topLeftArgb,
                                    topRightArgb = top.topRightArgb,
                                    botLeftArgb = top.botLeftArgb,
                                    botRightArgb = top.botRightArgb,
                                )
                            }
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

    private class TopBackdropSample(
        val lum: Float,
        val topLeftArgb: Int,
        val topRightArgb: Int,
        val botLeftArgb: Int,
        val botRightArgb: Int,
    )

    /**
     * Reads uncovered live app pixels at `y = 1..2 px` (above our camouflage layer which starts at `y = 3 px`)
     * and `y = sbH + 2 px` (just below the status bar):
     * - Zero self-feedback even when takeScreenshot includes accessibility overlays!
     * - 100% free of Android notification icon glyphs (which sit at `y ≈ 24%..78%` of `sbH`).
     */
    private fun measureTopBackdrop(b: Bitmap, sbH: Int): TopBackdropSample {
        val w = b.width
        val h = b.height
        val y1 = 1.coerceAtMost(h - 1)
        val y2 = 2.coerceAtMost(h - 1)
        val yBelow = (sbH + 2).coerceIn(0, h - 1)

        val rL = IntArray(18); val gL = IntArray(18); val bL = IntArray(18)
        val rR = IntArray(18); val gR = IntArray(18); val bR = IntArray(18)
        val brL = IntArray(9); val bgL = IntArray(9); val bbL = IntArray(9)
        val brR = IntArray(9); val bgR = IntArray(9); val bbR = IntArray(9)
        val lums = FloatArray(36)
        var kL = 0; var kR = 0; var kLum = 0

        for (i in 0 until 9) {
            val frac = i / 8f
            val xL = ((w * (0.12f + 0.24f * frac)).toInt()).coerceIn(0, w - 1)
            val xR = ((w * (0.64f + 0.24f * frac)).toInt()).coerceIn(0, w - 1)

            for (yy in intArrayOf(y1, y2)) {
                val pL = b.getPixel(xL, yy)
                rL[kL] = pL shr 16 and 255; gL[kL] = pL shr 8 and 255; bL[kL] = pL and 255; kL++
                lums[kLum++] = pixelLum(pL)

                val pR = b.getPixel(xR, yy)
                rR[kR] = pR shr 16 and 255; gR[kR] = pR shr 8 and 255; bR[kR] = pR and 255; kR++
                lums[kLum++] = pixelLum(pR)
            }

            val pbL = b.getPixel(xL, yBelow)
            brL[i] = pbL shr 16 and 255; bgL[i] = pbL shr 8 and 255; bbL[i] = pbL and 255

            val pbR = b.getPixel(xR, yBelow)
            brR[i] = pbR shr 16 and 255; bgR[i] = pbR shr 8 and 255; bbR[i] = pbR and 255
        }

        rL.sort(); gL.sort(); bL.sort()
        rR.sort(); gR.sort(); bR.sort()
        brL.sort(); bgL.sort(); bbL.sort()
        brR.sort(); bgR.sort(); bbR.sort()
        lums.sort()

        val mrL = rL[9]; val mgL = gL[9]; val mbL = bL[9]
        val mrR = rR[9]; val mgR = gR[9]; val mbR = bR[9]
        val topLeft = (0xFF shl 24) or (mrL shl 16) or (mgL shl 8) or mbL
        val topRight = (0xFF shl 24) or (mrR shl 16) or (mgR shl 8) or mbR

        val diffL = abs(mrL - brL[4]) + abs(mgL - bgL[4]) + abs(mbL - bbL[4])
        val botLeft = if (diffL <= 55) (0xFF shl 24) or (brL[4] shl 16) or (bgL[4] shl 8) or bbL[4] else topLeft

        val diffR = abs(mrR - brR[4]) + abs(mgR - bgR[4]) + abs(mbR - bbR[4])
        val botRight = if (diffR <= 55) (0xFF shl 24) or (brR[4] shl 16) or (bgR[4] shl 8) or bbR[4] else topRight

        return TopBackdropSample(
            lum = lums[18],
            topLeftArgb = topLeft,
            topRightArgb = topRight,
            botLeftArgb = botLeft,
            botRightArgb = botRight,
        )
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
        listOf(island, islandAura, status, nav).forEach { safeRemove(it) }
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
        runCatching {
            if (v.isAttachedToWindow) {
                runCatching { wm.removeViewImmediate(v) }.onFailure { wm.removeView(v) }
            }
        }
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
            val inLauncher = SystemState.foregroundPkg == packageName && !SystemState.keyguardLocked
            val hideGame = Prefs.sbHideInGames && SystemState.isForegroundGame
            val hideFull = Prefs.sbHideFullscreen && !inLauncher && !SystemState.systemStatusBarVisible
            val hideSystemOverlay = SystemState.keyguardLocked || SystemState.shadeOpen
            val show = !inLauncher && !hideGame && !hideFull && !hideSystemOverlay
            val alpha by animateFloatAsState(if (show) 1f else 0f, tween(160), label = "sba")

            val useSeamlessCamo = Prefs.sbOverlayBg == 0 && Prefs.sbHideSystemIcons
            val animTopL by animateColorAsState(Color(SystemState.appSbTopLeftArgb), tween(150), label = "sbTL")
            val animTopR by animateColorAsState(Color(SystemState.appSbTopRightArgb), tween(150), label = "sbTR")
            val animBotL by animateColorAsState(Color(SystemState.appSbBotLeftArgb), tween(150), label = "sbBL")
            val animBotR by animateColorAsState(Color(SystemState.appSbBotRightArgb), tween(150), label = "sbBR")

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
                    if (useSeamlessCamo) {
                        // Leaves top 3 physical pixels at the screen bezel transparent for live color sensing,
                        // while seamlessly covering 100% of Android's notification icons & native clock below!
                        Canvas(Modifier.fillMaxSize()) {
                            val topOffset = 3f.coerceAtMost(size.height * 0.1f)
                            val coverH = (size.height - topOffset).coerceAtLeast(1f)
                            val halfW = size.width * 0.50f
                            drawRect(
                                brush = Brush.verticalGradient(
                                    colors = listOf(animTopL, animBotL),
                                    startY = topOffset,
                                    endY = size.height
                                ),
                                topLeft = Offset(0f, topOffset),
                                size = Size(halfW + 2f, coverH)
                            )
                            drawRect(
                                brush = Brush.verticalGradient(
                                    colors = listOf(animTopR, animBotR),
                                    startY = topOffset,
                                    endY = size.height
                                ),
                                topLeft = Offset(halfW, topOffset),
                                size = Size(size.width - halfW, coverH)
                            )
                        }
                    }
                    StatusBar(
                        color = fg,
                        height = hDp,
                        centerGapDp = if (isLandscape) 18f else Prefs.islandWidth + Prefs.sbIslandGap,
                        subtleShadow = Prefs.sbOverlayBg == 0 && !useSeamlessCamo
                    )
                }
            }
        }
        safeAdd(status, statusParams())
        // Keep Dynamic Island Aura & Capsule layered cleanly above Status Bar
        islandAura?.let { v -> islandAuraLp?.let { lp -> safeRemove(v); safeAdd(v, lp) } }
        island?.let { v -> islandLp?.let { lp -> safeRemove(v); safeAdd(v, lp) } }
    }

    /**
     * Creates TWO fixed-size, immovable windows:
     *  1) [islandAura]: FLAG_NOT_TOUCHABLE passive light bloom canvas (never resizes, never intercepts touches)
     *  2) [island]: exact [pillW] x [pillH] stationary touchable capsule (0 resizing, 0 movement ever!)
     */
    private fun showIsland() {
        if (island != null) return
        val side = islandAnchor == IslandAnchor.LEFT || islandAnchor == IslandAnchor.RIGHT
        val pillW = if (side) dp(Prefs.islandHeight) else dp(Prefs.islandWidth)
        val pillH = if (side) dp(Prefs.islandWidth) else dp(Prefs.islandHeight)
        val auraPad = dp(ISLAND_AURA_PAD_DP)

        val aLp = base(pillW + auraPad * 2, pillH + auraPad * 2, touchable = false)
        val cLp = base(pillW, pillH, touchable = true)
        islandAuraLp = aLp
        islandLp = cLp

        islandAura = compose {
            IslandAuraOverlay(anchor = islandAnchor)
        }
        island = compose {
            IslandCapsuleOverlay(
                anchor = islandAnchor,
                onGlobalAction = ::action,
                onOpenSettings = {
                    if (!MainActivity.openSettingsDirect()) {
                        runCatching {
                            startActivity(
                                Intent(this@GlassOverlayService, MainActivity::class.java)
                                    .putExtra("settings", true)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                }
            )
        }

        positionIsland(apply = false)
        safeAdd(islandAura, aLp)
        safeAdd(island, cLp)
    }

    /** Positions both the fixed Capsule and its passive Aura to sub-pixel match the physical camera cutout. */
    private fun positionIsland(apply: Boolean = true) {
        val cLp = islandLp ?: return
        val aLp = islandAuraLp ?: return
        val metrics = wm.currentWindowMetrics
        val sw = metrics.bounds.width().coerceAtLeast(1)
        val sh = metrics.bounds.height().coerceAtLeast(1)
        val cutout = metrics.windowInsets.displayCutout

        val side = islandAnchor == IslandAnchor.LEFT || islandAnchor == IslandAnchor.RIGHT
        val pillW = if (side) dp(Prefs.islandHeight) else dp(Prefs.islandWidth)
        val pillH = if (side) dp(Prefs.islandWidth) else dp(Prefs.islandHeight)
        val auraPad = dp(ISLAND_AURA_PAD_DP)

        cLp.width = pillW
        cLp.height = pillH
        aLp.width = pillW + auraPad * 2
        aLp.height = pillH + auraPad * 2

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
                cLp.gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
                cLp.x = (camX - pillW / 2 + dp(Prefs.islandY)).coerceAtLeast(0)
                cLp.y = (camY - sh / 2) + dp(Prefs.islandX)

                aLp.gravity = cLp.gravity
                aLp.x = cLp.x - auraPad
                aLp.y = cLp.y
            }
            IslandAnchor.RIGHT -> {
                val camX = rect?.centerX() ?: (sw - portraitCamDepthPx)
                val camY = rect?.centerY() ?: (portraitCamRatio * sh).toInt()
                cLp.gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
                cLp.x = ((sw - camX) - pillW / 2 + dp(Prefs.islandY)).coerceAtLeast(0)
                cLp.y = (camY - sh / 2) - dp(Prefs.islandX)

                aLp.gravity = cLp.gravity
                aLp.x = cLp.x - auraPad
                aLp.y = cLp.y
            }
            IslandAnchor.BOTTOM -> {
                val camX = rect?.centerX() ?: ((1f - portraitCamRatio) * sw).toInt()
                val camY = rect?.centerY() ?: (sh - portraitCamDepthPx)
                cLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                cLp.x = (camX - sw / 2) - dp(Prefs.islandX)
                cLp.y = ((sh - camY) - pillH / 2 + dp(Prefs.islandY)).coerceAtLeast(0)

                aLp.gravity = cLp.gravity
                aLp.x = cLp.x
                aLp.y = cLp.y - auraPad
            }
            else -> {
                val camX = rect?.centerX() ?: (portraitCamRatio * sw).toInt()
                val camY = rect?.centerY() ?: portraitCamDepthPx
                cLp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                cLp.x = (camX - sw / 2) + dp(Prefs.islandX)
                cLp.y = (camY - pillH / 2 + dp(Prefs.islandY)).coerceAtLeast(0)

                aLp.gravity = cLp.gravity
                aLp.x = cLp.x
                aLp.y = cLp.y - auraPad
            }
        }

        if (apply) {
            safeUpdate(islandAura, aLp)
            safeUpdate(island, cLp)
        }
    }

    private fun isOnLockScreenFace(): Boolean =
        SystemState.keyguardLocked && (
            SystemState.shadeOpen ||
                SystemState.foregroundPkg == "com.android.systemui" ||
                SystemState.foregroundPkg.isBlank()
            )

    /**
     * Centered bottom gesture window: visible on Lock Screen too (passing swipe-up touches directly
     * to native Android Lock Screen unlock when standing on the Lock Screen face), leaves left & right
     * bottom app corners unblocked, and slims when keyboard is open.
     */
    private fun navParams(): WindowManager.LayoutParams {
        val screenW = wm.currentWindowMetrics.bounds.width().coerceAtLeast(dp(320f))
        val desiredW = dp(if (Prefs.navStyle == 2) Prefs.navWidth + 116f else Prefs.navWidth + 76f)
            .coerceAtMost(screenW)
        val effZone = if (SystemState.imeOpen && Prefs.navStyle != 2) {
            (Prefs.navZone * 0.68f).coerceAtLeast(13f)
        } else Prefs.navZone
        val desiredH = dp(if (Prefs.navStyle == 2) 48f + Prefs.navBottom else effZone + Prefs.navBottom)
        return base(desiredW, desiredH, touchable = !isOnLockScreenFace()).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        }
    }

    private fun showNav() {
        if (nav != null) return
        nav = compose {
            val inLauncher = SystemState.foregroundPkg == packageName && !SystemState.keyguardLocked
            val dimInGame = !SystemState.keyguardLocked && SystemState.isForegroundGame && !inLauncher
            val alpha by animateFloatAsState(if (dimInGame) 0.35f else 1f, tween(200), label = "nava")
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
