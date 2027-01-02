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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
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
            snapshotFlow { Triple(Prefs.sbOverlayBg, Prefs.sbHideSystemIcons, Prefs.sbFadeSpread) }
                .collect {
                    status?.let { v -> safeUpdate(v, statusParams()) }
                    scheduleLuminanceSample(90L, urgent = true)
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
                    scheduleLuminanceSample(180L, withSettleFollowUp = true)
                }
            }
        }
    }

    // ------------------------------------------------------------------ Smart Luminance & Feathered Backdrop Sampler
    private fun statusFeatherPx(): Int =
        if (Prefs.sbOverlayBg == 0 && Prefs.sbHideSystemIcons) dp(Prefs.sbFadeSpread) else 0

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
            val minGap = if (urgent) 100L else 320L
            val now = SystemClock.uptimeMillis()
            val waitMore = (minGap - (now - lastSampleUptime)).coerceAtLeast(0L)
            if (waitMore > 0L) delay(waitMore)
            captureAndMeasureLuminance()
        }
        if (withSettleFollowUp) {
            settleSampleJob?.cancel()
            settleSampleJob = scope.launch {
                delay(420L)
                val now = SystemClock.uptimeMillis()
                val waitMore = (220L - (now - lastSampleUptime)).coerceAtLeast(0L)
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
        val featherPx = statusFeatherPx()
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
                            val top = measureTopBackdrop(sw, sbH, featherPx)
                            val botLum = measureBottomMedian(sw, navSkipAbovePx, navLevelPx)
                            scope.launch {
                                SystemState.applyAppLuminance(
                                    topLum = top.lum,
                                    bottomLum = botLum,
                                    zonesArgb = top.zonesArgb,
                                    legacyDistinctBar = top.legacyBar,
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
        val zonesArgb: IntArray,
        val legacyBar: Boolean,
    )

    private val pinholeXFracs = floatArrayOf(0.11f, 0.25f, 0.37f, 0.63f, 0.75f, 0.89f)

    /**
     * Intelligent multi-zone status bar sampler:
     * 1) Reads 6 invisible 1x1 micro-pinholes at `y = 0` + 24 uncovered pixels just below the faded
     *    status bar feather (`y = sbH + featherPx + 3..7`) -> ZERO self-feedback!
     * 2) Dominant-cluster outlier rejection: small avatars/icons/text on one side are ignored when the
     *    app header shares a dominant background colour.
     * 3) 3-pass `[0.25, 0.50, 0.25]` Gaussian spatial blur across all 6 horizontal zones so any genuine
     *    colour transition across the screen is softly diffused with zero vertical seam!
     */
    private fun measureTopBackdrop(b: Bitmap, sbH: Int, featherPx: Int): TopBackdropSample {
        val w = b.width
        val h = b.height

        // 1. Read the 6 1x1 top-edge micro-pinholes at y = 0 (true statusBarColor ground truth)
        val pinR = IntArray(6); val pinG = IntArray(6); val pinB = IntArray(6)
        val pinLums = FloatArray(6)
        for (z in 0 until 6) {
            val px = ((w * pinholeXFracs[z]).toInt()).coerceIn(0, w - 1)
            val p = b.getPixel(px, 0)
            pinR[z] = p shr 16 and 255
            pinG[z] = p shr 8 and 255
            pinB[z] = p and 255
            pinLums[z] = pixelLum(p)
        }

        // 2. Read 24 uncovered points (4 per zone x 2 rows) just below the faded overlay
        val yA = (sbH + featherPx + 3).coerceIn(0, h - 1)
        val yB = (sbH + featherPx + 8).coerceIn(0, h - 1)
        val belowR = IntArray(6); val belowG = IntArray(6); val belowB = IntArray(6)
        val allBelowR = IntArray(48); val allBelowG = IntArray(48); val allBelowB = IntArray(48)
        val allBelowLum = FloatArray(48)
        var idxAll = 0
        for (z in 0 until 6) {
            val zr = IntArray(8); val zg = IntArray(8); val zb = IntArray(8)
            var k = 0
            val xStart = 0.06f + z * 0.148f
            for (s in 0 until 4) {
                val x = ((w * (xStart + s * 0.036f)).toInt()).coerceIn(0, w - 1)
                for (yy in intArrayOf(yA, yB)) {
                    val p = b.getPixel(x, yy)
                    val rr = p shr 16 and 255; val gg = p shr 8 and 255; val bb = p and 255
                    zr[k] = rr; zg[k] = gg; zb[k] = bb; k++
                    allBelowR[idxAll] = rr; allBelowG[idxAll] = gg; allBelowB[idxAll] = bb
                    allBelowLum[idxAll] = pixelLum(p); idxAll++
                }
            }
            zr.sort(); zg.sort(); zb.sort()
            belowR[z] = zr[4]; belowG[z] = zg[4]; belowB[z] = zb[4]
        }

        allBelowR.sort(); allBelowG.sort(); allBelowB.sort(); allBelowLum.sort()
        val domBelowR = allBelowR[24]; val domBelowG = allBelowG[24]; val domBelowB = allBelowB[24]
        val belowMedLum = allBelowLum[24]

        val sortedPinR = pinR.clone().also { it.sort() }
        val sortedPinG = pinG.clone().also { it.sort() }
        val sortedPinB = pinB.clone().also { it.sort() }
        val sortedPinLum = pinLums.clone().also { it.sort() }
        val domPinR = sortedPinR[3]; val domPinG = sortedPinG[3]; val domPinB = sortedPinB[3]
        val pinMedLum = sortedPinLum[3]

        // Detect legacy distinct black/coloured window.statusBarColor above a different app body
        val pinVsBelowDist = abs(domPinR - domBelowR) + abs(domPinG - domBelowG) + abs(domPinB - domBelowB)
        val pinUniformCount = (0 until 6).count {
            abs(pinR[it] - domPinR) + abs(pinG[it] - domPinG) + abs(pinB[it] - domPinB) <= 24
        }
        val isLegacyDistinct = pinMedLum < 0.04f && belowMedLum > 0.35f && pinUniformCount >= 5

        // Choose base zone colours: blend y=0 ground truth with below-bar clean background
        val fr = FloatArray(6); val fg = FloatArray(6); val fb = FloatArray(6)
        if (isLegacyDistinct || (pinUniformCount >= 5 && pinVsBelowDist > 90)) {
            // App has its own solid top toolbar / statusBarColor at y = 0
            for (z in 0 until 6) {
                fr[z] = domPinR.toFloat(); fg[z] = domPinG.toFloat(); fb[z] = domPinB.toFloat()
            }
        } else {
            // Check if the app has a single dominant background across the header (e.g. Google Discover, Chrome, WhatsApp)
            val belowUniformCount = (0 until 6).count {
                abs(belowR[it] - domBelowR) + abs(belowG[it] - domBelowG) + abs(belowB[it] - domBelowB) <= 34
            }
            if (pinUniformCount >= 4 && pinVsBelowDist <= 42) {
                // Both top pinholes and below-bar agree on one clean app header colour -> 100% uniform, zero stray avatar tint!
                val ur = (domPinR * 0.55f + domBelowR * 0.45f)
                val ug = (domPinG * 0.55f + domBelowG * 0.45f)
                val ub = (domPinB * 0.55f + domBelowB * 0.45f)
                for (z in 0 until 6) { fr[z] = ur; fg[z] = ug; fb[z] = ub }
            } else if (belowUniformCount >= 4 && pinUniformCount >= 3) {
                for (z in 0 until 6) {
                    val pDist = abs(pinR[z] - domBelowR) + abs(pinG[z] - domBelowG) + abs(pinB[z] - domBelowB)
                    if (pDist <= 48) {
                        fr[z] = domBelowR.toFloat(); fg[z] = domBelowG.toFloat(); fb[z] = domBelowB.toFloat()
                    } else {
                        fr[z] = pinR[z] * 0.45f + domBelowR * 0.55f
                        fg[z] = pinG[z] * 0.45f + domBelowG * 0.55f
                        fb[z] = pinB[z] * 0.45f + domBelowB * 0.55f
                    }
                }
            } else {
                // Genuine multi-colour photo / banner at the top -> blend top & below per zone
                for (z in 0 until 6) {
                    fr[z] = pinR[z] * 0.60f + belowR[z] * 0.40f
                    fg[z] = pinG[z] * 0.60f + belowG[z] * 0.40f
                    fb[z] = pinB[z] * 0.60f + belowB[z] * 0.40f
                }
            }
        }

        // 3-pass Gaussian horizontal spatial blur [0.25, 0.50, 0.25] so colour differences are always silky & diffused
        val tr = FloatArray(6); val tg = FloatArray(6); val tb = FloatArray(6)
        repeat(3) {
            for (z in 0 until 6) {
                val l = (z - 1).coerceAtLeast(0)
                val r = (z + 1).coerceAtMost(5)
                tr[z] = 0.25f * fr[l] + 0.50f * fr[z] + 0.25f * fr[r]
                tg[z] = 0.25f * fg[l] + 0.50f * fg[z] + 0.25f * fg[r]
                tb[z] = 0.25f * fb[l] + 0.50f * fb[z] + 0.25f * fb[r]
            }
            for (z in 0 until 6) { fr[z] = tr[z]; fg[z] = tg[z]; fb[z] = tb[z] }
        }

        val outZones = IntArray(6)
        var lumSum = 0f
        for (z in 0 until 6) {
            val rr = fr[z].toInt().coerceIn(0, 255)
            val gg = fg[z].toInt().coerceIn(0, 255)
            val bb = fb[z].toInt().coerceIn(0, 255)
            val argb = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
            outZones[z] = argb
            lumSum += pixelLum(argb)
        }

        return TopBackdropSample(
            lum = lumSum / 6f,
            zonesArgb = outZones,
            legacyBar = isLegacyDistinct,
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
        base(WindowManager.LayoutParams.MATCH_PARENT, statusHeight() + statusFeatherPx(), false)
            .apply { gravity = Gravity.TOP }

    private fun showStatus() {
        if (status != null) return
        status = compose {
            val inLauncher = SystemState.foregroundPkg == packageName && !SystemState.keyguardLocked
            val hideGame = Prefs.sbHideInGames && SystemState.isForegroundGame
            val hideFull = Prefs.sbHideFullscreen && !inLauncher && !SystemState.systemStatusBarVisible
            val hideSystemOverlay = SystemState.keyguardLocked || SystemState.shadeOpen
            val show = !inLauncher && !hideGame && !hideFull && !hideSystemOverlay
            val alpha by animateFloatAsState(if (show) 1f else 0f, tween(180), label = "sba")

            val useFeatheredFade = Prefs.sbOverlayBg == 0 && Prefs.sbHideSystemIcons
            val z0 by animateColorAsState(Color(SystemState.appSbZ0), tween(240), label = "sbz0")
            val z1 by animateColorAsState(Color(SystemState.appSbZ1), tween(240), label = "sbz1")
            val z2 by animateColorAsState(Color(SystemState.appSbZ2), tween(240), label = "sbz2")
            val z3 by animateColorAsState(Color(SystemState.appSbZ3), tween(240), label = "sbz3")
            val z4 by animateColorAsState(Color(SystemState.appSbZ4), tween(240), label = "sbz4")
            val z5 by animateColorAsState(Color(SystemState.appSbZ5), tween(240), label = "sbz5")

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
                val sbHPx = statusHeight().toFloat()
                val hDp = sbHPx / resources.displayMetrics.density
                Box(Modifier.fillMaxSize().alpha(alpha)) {
                    if (Prefs.sbOverlayBg != 0) {
                        Box(Modifier.fillMaxWidth().height(hDp.dp).background(bg))
                    } else if (useFeatheredFade) {
                        // Diffused, fading atmospheric mask:
                        // - Continuous 6-zone blurred horizontal gradient (zero vertical colour seam!)
                        // - Multi-stop cosine vertical fade-out (dissolves smoothly into app content, never a flat slab!)
                        Canvas(
                            Modifier.fillMaxSize().graphicsLayer {
                                compositingStrategy = CompositingStrategy.Offscreen
                            }
                        ) {
                            val paintH = if (SystemState.appSbLegacyBar) sbHPx.coerceAtMost(size.height) else size.height
                            if (paintH > 2f) {
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        colors = listOf(z0, z1, z2, z3, z4, z5),
                                        startX = 0f,
                                        endX = size.width
                                    ),
                                    topLeft = Offset.Zero,
                                    size = Size(size.width, paintH)
                                )

                                val hold = if (SystemState.appSbLegacyBar) 0.86f
                                else (sbHPx * 0.73f / paintH).coerceIn(0.36f, 0.76f)
                                val span = (1f - hold).coerceAtLeast(0.08f)

                                drawRect(
                                    brush = Brush.verticalGradient(
                                        0.00f to Color.Black,
                                        hold to Color.Black.copy(alpha = 0.96f),
                                        (hold + span * 0.20f) to Color.Black.copy(alpha = 0.82f),
                                        (hold + span * 0.42f) to Color.Black.copy(alpha = 0.54f),
                                        (hold + span * 0.65f) to Color.Black.copy(alpha = 0.24f),
                                        (hold + span * 0.85f) to Color.Black.copy(alpha = 0.07f),
                                        1.00f to Color.Transparent,
                                        startY = 0f,
                                        endY = paintH
                                    ),
                                    topLeft = Offset.Zero,
                                    size = Size(size.width, paintH),
                                    blendMode = BlendMode.DstIn
                                )

                                // Six invisible 1x1 sub-millimeter micro-pinholes at y = 0 for live zero-feedback sensing
                                for (frac in pinholeXFracs) {
                                    val px = (size.width * frac).coerceIn(0f, (size.width - 1f).coerceAtLeast(0f))
                                    drawRect(
                                        color = Color.Black,
                                        topLeft = Offset(px, 0f),
                                        size = Size(1f, 1f),
                                        blendMode = BlendMode.Clear
                                    )
                                }
                            }
                        }
                    }

                    Box(Modifier.fillMaxWidth().height(hDp.dp)) {
                        StatusBar(
                            color = fg,
                            height = hDp,
                            centerGapDp = if (isLandscape) 18f else Prefs.islandWidth + Prefs.sbIslandGap,
                            subtleShadow = Prefs.sbOverlayBg == 0 && !useFeatheredFade
                        )
                    }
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
