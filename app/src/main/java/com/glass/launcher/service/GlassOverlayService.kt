package com.glass.launcher.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.Dp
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
 * System-wide layer: Dynamic Island, optional iOS status bar and the gesture navigation bar.
 * Accessibility overlays need no "draw over apps" permission and can trigger Home/Back/Recents.
 */
class GlassOverlayService : AccessibilityService() {
    companion object {
        var instance: GlassOverlayService? = null
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var wm: WindowManager
    private val owner = OverlayOwner()
    private var island: ComposeView? = null
    private var status: ComposeView? = null
    private var nav: ComposeView? = null
    private var islandLp: WindowManager.LayoutParams? = null
    private var shrinkJob: Job? = null

    override fun onServiceConnected() {
        instance = this
        Prefs.init(this)
        SystemState.start(this)
        SystemState.overlayRunning = true
        wm = getSystemService(WindowManager::class.java)
        owner.start()
        scope.launch {
            snapshotFlow { Triple(Prefs.islandEnabled, Prefs.sbOverlayApps && Prefs.sbEnabled, Prefs.navEnabled) }
                .collect { (i, s, n) ->
                    if (s) showStatus() else remove(status).also { status = null }
                    if (i) showIsland() else remove(island).also { island = null }
                    if (n) showNav() else remove(nav).also { nav = null }
                }
        }
        scope.launch {
            snapshotFlow { listOf(Prefs.islandX, Prefs.islandY, Prefs.islandHeight, Prefs.islandAutoCutout) }
                .collect { positionIsland() }
        }
        scope.launch {
            snapshotFlow { Prefs.navZone + Prefs.navBottom + Prefs.navStyle }.collect {
                nav?.let { v -> wm.updateViewLayout(v, navParams()) }
            }
        }
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val p = e.packageName?.toString() ?: return
        if (p == "com.android.systemui" || p.contains("inputmethod") || p.contains("keyboard")) return
        SystemState.foregroundPkg = p
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        SystemState.overlayRunning = false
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
        setContent(content)
    }

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    private fun statusHeight(): Int = wm.currentWindowMetrics.windowInsets
        .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top.coerceAtLeast(dp(32f))

    private fun showStatus() {
        if (status != null) return
        val h = statusHeight()
        val lp = base(WindowManager.LayoutParams.MATCH_PARENT, h, false).apply { gravity = Gravity.TOP }
        status = compose {
            val inLauncher = SystemState.foregroundPkg == packageName
            if (!inLauncher) {
                val bg = when (Prefs.sbOverlayBg) { 1 -> Color.Black; 2 -> Color(0xB3000000); else -> Color.Transparent }
                Box(Modifier.fillMaxSize().background(bg)) {
                    StatusBar(Color.White, height = h / resources.displayMetrics.density)
                }
            }
        }
        wm.addView(status, lp)
        island?.let { wm.removeView(it); wm.addView(it, islandLp) } // keep island on top
    }

    private fun showIsland() {
        if (island != null) return
        val lp = base(dp(Prefs.islandWidth), dp(Prefs.islandHeight), true).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        islandLp = lp
        island = compose {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                DynamicIsland(onTarget = ::resizeIsland, onLongPress = {
                    startActivity(Intent(this@GlassOverlayService, MainActivity::class.java)
                        .putExtra("settings", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                })
            }
        }
        positionIsland(apply = false)
        wm.addView(island, lp)
    }

    private fun positionIsland(apply: Boolean = true) {
        val lp = islandLp ?: return
        val metrics = wm.currentWindowMetrics
        val rect = metrics.windowInsets.displayCutout?.boundingRectTop?.takeIf { !it.isEmpty && Prefs.islandAutoCutout }
        val h = dp(Prefs.islandHeight)
        val cy = rect?.centerY() ?: (statusHeight() / 2)
        val cx = rect?.let { it.centerX() - metrics.bounds.width() / 2 } ?: 0
        lp.y = (cy - h / 2 + dp(Prefs.islandY)).coerceAtLeast(0)
        lp.x = cx + dp(Prefs.islandX)
        if (apply) island?.let { runCatching { wm.updateViewLayout(it, lp) } }
    }

    /** Grow the window immediately, shrink after the spring animation finished. */
    private fun resizeIsland(w: Dp, h: Dp) {
        val lp = islandLp ?: return
        val tw = dp(w.value); val th = dp(h.value)
        shrinkJob?.cancel()
        if (tw >= lp.width || th >= lp.height) {
            lp.width = maxOf(tw, lp.width); lp.height = maxOf(th, lp.height)
            island?.let { runCatching { wm.updateViewLayout(it, lp) } }
        }
        shrinkJob = scope.launch {
            delay(650)
            lp.width = tw; lp.height = th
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
            NavBar(onAction = ::action, lightBackground = inLauncher && !SystemState.wallpaperDarkTop)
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
