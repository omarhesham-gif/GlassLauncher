package com.glass.launcher

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.glass.launcher.core.Apps
import com.glass.launcher.core.Prefs
import com.glass.launcher.core.SystemState
import com.glass.launcher.ui.LauncherRoot
import kotlinx.coroutines.flow.MutableSharedFlow

class GlassApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        SystemState.start(this)
        Apps.start(this)
    }
}

class MainActivity : ComponentActivity() {
    companion object {
        private var resumedInstance: MainActivity? = null

        fun openSettingsDirect(): Boolean {
            val act = resumedInstance ?: return false
            act.settingsOpen.value = true
            return true
        }

        fun refreshSystemBars() {
            resumedInstance?.syncSystemBars()
        }
    }

    private val homeEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val settingsOpen = mutableStateOf(false)
    private var wasPaused = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        SystemState.start(this)
        Apps.start(this)
        // A Home app must never close on Back.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {}
        })
        settingsOpen.value = intent?.getBooleanExtra("settings", false) == true
        setContent { LauncherRoot(homeEvents, settingsOpen) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("settings", false)) {
            settingsOpen.value = true
        } else {
            homeEvents.tryEmit(Unit)
        }
    }

    override fun onPause() {
        if (resumedInstance === this) resumedInstance = null
        super.onPause()
        wasPaused = true
    }

    override fun onDestroy() {
        if (resumedInstance === this) resumedInstance = null
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) syncSystemBars()
    }

    override fun onResume() {
        super.onResume()
        resumedInstance = this
        SystemState.updateForeground(this, packageName)
        if (wasPaused) {
            wasPaused = false
            SystemState.homeReturnTrigger = SystemClock.uptimeMillis()
        }
        syncSystemBars()
    }

    fun syncSystemBars() {
        runCatching {
            WindowCompat.getInsetsController(window, window.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (Prefs.sbEnabled) hide(WindowInsetsCompat.Type.statusBars())
                else show(WindowInsetsCompat.Type.statusBars())
                if (Prefs.navEnabled && SystemState.overlayRunning) hide(WindowInsetsCompat.Type.navigationBars())
                else show(WindowInsetsCompat.Type.navigationBars())
            }
        }
    }
}
