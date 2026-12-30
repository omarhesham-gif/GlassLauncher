package com.glass.launcher

import android.app.Application
import android.content.Intent
import android.os.Bundle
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
    }
}

class MainActivity : ComponentActivity() {
    private val homeEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val settingsOpen = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        SystemState.start(this)
        Apps.start(this)
        // A Home app must never close on Back.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) { override fun handleOnBackPressed() {} })
        settingsOpen.value = intent?.getBooleanExtra("settings", false) == true
        setContent { LauncherRoot(homeEvents, settingsOpen) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("settings", false)) settingsOpen.value = true else homeEvents.tryEmit(Unit)
    }

    override fun onResume() {
        super.onResume()
        SystemState.foregroundPkg = packageName
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (Prefs.sbEnabled) hide(WindowInsetsCompat.Type.statusBars()) else show(WindowInsetsCompat.Type.statusBars())
            if (Prefs.navEnabled && SystemState.overlayRunning) hide(WindowInsetsCompat.Type.navigationBars())
            else show(WindowInsetsCompat.Type.navigationBars())
        }
    }
}
