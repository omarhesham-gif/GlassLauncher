package com.glass.launcher.core

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.session.MediaController
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

data class MediaInfo(
    val title: String, val artist: String, val art: Bitmap?, val playing: Boolean,
    val pkg: String, val controller: MediaController?
)

data class Flash(
    val kind: Int, val pkg: String, val title: String, val text: String,
    val icon: Drawable?, val intent: PendingIntent? = null,
    val extra: Int = 0,
    val stamp: Long = System.currentTimeMillis()
) {
    companion object {
        const val NOTIF = 0
        const val CHARGING = 1
        const val UNPLUGGED = 2
        const val RINGER = 3
        const val HEADSET = 4
        const val TIMER_DONE = 5
    }
}

/** Live phone state shared by the launcher and the overlay service. */
object SystemState {
    var battery by mutableIntStateOf(100)
    var charging by mutableStateOf(false)
    var powerSave by mutableStateOf(false)
    var wifiOn by mutableStateOf(false)
    var wifiLevel by mutableIntStateOf(0)        // 0..3
    var cellLevel by mutableIntStateOf(0)        // 0..4
    var hasSim by mutableStateOf(true)
    var mobileData by mutableStateOf(false)
    var airplane by mutableStateOf(false)
    var silent by mutableStateOf(false)
    var ringerMode by mutableIntStateOf(AudioManager.RINGER_MODE_NORMAL)
    var dnd by mutableStateOf(false)
    var torchOn by mutableStateOf(false)
    var hasTorch by mutableStateOf(false)
    var media by mutableStateOf<MediaInfo?>(null)
    var flash by mutableStateOf<Flash?>(null)

    // Foreground & game/fullscreen tracking
    var foregroundPkg by mutableStateOf("")
    var isForegroundGame by mutableStateOf(false)
    var systemStatusBarVisible by mutableStateOf(true)
    var systemDarkTheme by mutableStateOf(true)
    var screenRotation by mutableIntStateOf(Surface.ROTATION_0)
    var overlayRunning by mutableStateOf(false)

    // Smart background luminance tracking (Wallpaper + Live App sampling with hysteresis)
    var wallpaperRawTopLum by mutableFloatStateOf(0.18f)
    var wallpaperRawBottomLum by mutableFloatStateOf(0.18f)
    val wallpaperDarkTop: Boolean
        get() = wallpaperRawTopLum * (1f - Prefs.wallpaperDim) < 0.54f
    val wallpaperDarkBottom: Boolean
        get() = wallpaperRawBottomLum * (1f - Prefs.wallpaperDim) < 0.54f

    var launcherSettingsOpen by mutableStateOf(false)
    var appTopLight by mutableStateOf(false)     // true when app header behind Status Bar is light
    var appBottomLight by mutableStateOf(false)  // true when app bottom behind Nav Bar is light

    /** Hysteresis deadband (0.46..0.56) prevents flickering on mid-grey backgrounds. */
    fun applyAppLuminance(topLum: Float, bottomLum: Float) {
        if (topLum >= 0f) {
            appTopLight = when {
                appTopLight && topLum < 0.46f -> false
                !appTopLight && topLum > 0.56f -> true
                else -> appTopLight
            }
        }
        if (bottomLum >= 0f) {
            appBottomLight = when {
                appBottomLight && bottomLum < 0.46f -> false
                !appBottomLight && bottomLum > 0.56f -> true
                else -> appBottomLight
            }
        }
    }

    // App launch / return iOS animation state
    var launchingApp by mutableStateOf<AppItem?>(null)
    var launchingBounds by mutableStateOf(Rect.Zero)
    var launchTrigger by mutableLongStateOf(0L)
    var lastLaunchedKey by mutableStateOf("")
    var homeReturnTrigger by mutableLongStateOf(0L)

    // Live countdown timer inside Dynamic Island
    var timerTotalSec by mutableIntStateOf(0)
    var timerRemainSec by mutableIntStateOf(0)
    var timerRunning by mutableStateOf(false)
    private var timerEndRealtime = 0L
    private var timerJob: Job? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val gameCache = ConcurrentHashMap<String, Boolean>()
    private var torchCamId: String? = null
    private var started = false
    private var battReady = false
    private var ringerReady = false
    private var audioReady = false

    private val gameKeywords = listOf(
        ".game", "games.", "worldbox", "turboprop", "simulator", "toptop",
        "pubg", "tencent.ig", "freefire", "dts.freefire", "roblox", "mojang.minecraft",
        "genshin", "mihoyo", "supercell", "brawlstars", "clash", "konami.pes",
        "efootball", "ea.gp.", "activision.callofduty", "garena", "gameloft",
        "zynga", "kiloo", "sybogames", "miniclip", "rovio", "king.candycrush",
        "carxtech", "madfinger", "netmarble", "netease"
    )
    private val enginePrefixes = listOf(
        "com.unity3d.", "org.godotengine.", "com.epicgames.ue4", "org.cocos2dx.", "com.badlogic.gdx"
    )

    fun invalidateGameCache() = gameCache.clear()

    fun isGamePackage(ctx: Context, pkg: String): Boolean {
        if (pkg.isBlank() || pkg == ctx.packageName || pkg == "com.android.systemui" || pkg == "com.android.settings") return false
        val overrides = Prefs.gamePackages
        if ("!$pkg" in overrides) return false
        if (pkg in overrides) return true
        return gameCache.getOrPut(pkg) { detectGame(ctx, pkg) }
    }

    private fun detectGame(ctx: Context, pkg: String): Boolean {
        val pm = ctx.packageManager
        val ai = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return false
        if (ai.category == ApplicationInfo.CATEGORY_GAME) return true
        @Suppress("DEPRECATION")
        if ((ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0) return true
        val low = pkg.lowercase()
        if (gameKeywords.any { low.contains(it) }) return true
        val pi = runCatching { pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES) }.getOrNull()
        if (pi?.activities?.any { act -> enginePrefixes.any { act.name.startsWith(it) } } == true) return true
        return false
    }

    fun updateForeground(ctx: Context, pkg: String) {
        if (pkg.isBlank()) return
        foregroundPkg = pkg
        isForegroundGame = isGamePackage(ctx, pkg)
        systemDarkTheme = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    fun onAppLaunching(app: AppItem, bounds: Rect) {
        launchingApp = app
        launchingBounds = bounds
        lastLaunchedKey = app.key
        launchTrigger = SystemClock.uptimeMillis()
    }

    fun startTimer(ctx: Context, seconds: Int) {
        timerJob?.cancel()
        timerTotalSec = seconds
        timerRemainSec = seconds
        timerRunning = true
        timerEndRealtime = SystemClock.elapsedRealtime() + seconds * 1000L
        runTimerLoop(ctx.applicationContext)
    }

    fun togglePauseTimer(ctx: Context) {
        if (timerTotalSec <= 0) return
        if (timerRunning) {
            timerRemainSec = (((timerEndRealtime - SystemClock.elapsedRealtime()) + 999L) / 1000L).toInt().coerceAtLeast(1)
            timerRunning = false
            timerJob?.cancel()
        } else if (timerRemainSec > 0) {
            timerRunning = true
            timerEndRealtime = SystemClock.elapsedRealtime() + timerRemainSec * 1000L
            runTimerLoop(ctx.applicationContext)
        }
    }

    fun cancelTimer() {
        timerJob?.cancel()
        timerRunning = false
        timerTotalSec = 0
        timerRemainSec = 0
    }

    private fun runTimerLoop(appCtx: Context) {
        timerJob?.cancel()
        timerJob = scope.launch {
            while (timerRunning) {
                val leftMs = timerEndRealtime - SystemClock.elapsedRealtime()
                if (leftMs <= 0L) {
                    timerRemainSec = 0
                    timerRunning = false
                    timerTotalSec = 0
                    flash = Flash(Flash.TIMER_DONE, "", tr("Timer Done", "انتهى المؤقت"), tr("Tap to dismiss", "اضغط للإغلاق"), null)
                    runCatching {
                        appCtx.getSystemService(Vibrator::class.java)
                            ?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 180, 110, 220), -1))
                    }
                    break
                }
                timerRemainSec = ((leftMs + 999L) / 1000L).toInt()
                delay(250L)
            }
        }
    }

    fun toggleTorch(ctx: Context) {
        val id = torchCamId ?: return
        val cm = ctx.getSystemService(CameraManager::class.java) ?: return
        runCatching { cm.setTorchMode(id, !torchOn) }
    }

    fun cycleRinger(ctx: Context) {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val next = when (am.ringerMode) {
            AudioManager.RINGER_MODE_NORMAL -> AudioManager.RINGER_MODE_VIBRATE
            AudioManager.RINGER_MODE_VIBRATE ->
                if (nm?.isNotificationPolicyAccessGranted == true) AudioManager.RINGER_MODE_SILENT
                else AudioManager.RINGER_MODE_NORMAL
            else -> AudioManager.RINGER_MODE_NORMAL
        }
        runCatching { am.ringerMode = next }
    }

    fun start(ctx: Context) {
        if (started) return
        started = true
        val c = ctx.applicationContext
        systemDarkTheme = (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

        // Torch / Flashlight
        runCatching {
            val cm = c.getSystemService(CameraManager::class.java)
            torchCamId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            hasTorch = torchCamId != null
            if (hasTorch) {
                cm.registerTorchCallback(object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                        if (cameraId == torchCamId) torchOn = enabled
                    }
                }, null)
            }
        }

        // Battery
        val batt = object : BroadcastReceiver() {
            override fun onReceive(context: Context, i: Intent) {
                val lvl = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100)
                val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                battery = lvl * 100 / scale
                val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, 0)
                val nowCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL &&
                    i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                if (nowCharging != charging && battReady) {
                    flash = Flash(if (nowCharging) Flash.CHARGING else Flash.UNPLUGGED, "", "", "", null)
                }
                charging = nowCharging
                battReady = true
            }
        }
        ContextCompat.registerReceiver(c, batt, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)

        // Power save / airplane / ringer / DND
        val pm = c.getSystemService(android.os.PowerManager::class.java)
        val am = c.getSystemService(AudioManager::class.java)
        val nm = c.getSystemService(NotificationManager::class.java)
        fun refreshMisc(action: String? = null) {
            powerSave = pm.isPowerSaveMode
            airplane = Settings.Global.getInt(c.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
            val prevRinger = ringerMode
            val prevDnd = dnd
            ringerMode = am.ringerMode
            silent = ringerMode != AudioManager.RINGER_MODE_NORMAL
            dnd = nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
            if (ringerReady && Prefs.islandRinger) {
                if (action == NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED && dnd != prevDnd) {
                    flash = Flash(
                        Flash.RINGER, "",
                        if (dnd) tr("Focus On", "التركيز مفعّل") else tr("Focus Off", "إيقاف التركيز"),
                        "", null, extra = if (dnd) 3 else 2
                    )
                } else if (action == AudioManager.RINGER_MODE_CHANGED_ACTION && ringerMode != prevRinger) {
                    val (label, code) = when (ringerMode) {
                        AudioManager.RINGER_MODE_SILENT -> tr("Silent", "صامت") to 0
                        AudioManager.RINGER_MODE_VIBRATE -> tr("Vibrate", "اهتزاز") to 1
                        else -> tr("Ring", "رنين") to 2
                    }
                    flash = Flash(Flash.RINGER, "", label, "", null, extra = code)
                }
            }
            ringerReady = true
        }
        refreshMisc()
        val misc = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = refreshMisc(intent.action)
        }
        ContextCompat.registerReceiver(c, misc, IntentFilter().apply {
            addAction(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        }, ContextCompat.RECEIVER_EXPORTED)

        // Headphones / Bluetooth audio device popup (zero extra permissions)
        runCatching {
            am.registerAudioDeviceCallback(object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                    if (!audioReady) { audioReady = true; return }
                    if (!Prefs.islandHeadset) return
                    val dev = addedDevices.firstOrNull { d ->
                        d.isSink && (
                            d.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                                d.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                                d.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                                d.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                                d.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                                d.type == AudioDeviceInfo.TYPE_USB_HEADSET
                            )
                    } ?: return
                    val name = dev.productName?.toString()?.takeIf { it.isNotBlank() && it != android.os.Build.MODEL }
                        ?: tr("Headphones", "سماعة الرأس")
                    flash = Flash(Flash.HEADSET, "", name, tr("Connected", "متصل"), null)
                }
            }, null)
        }

        // Wi-Fi + mobile data
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val wm = c.getSystemService(WifiManager::class.java)
        val wifiNets = HashSet<Network>()
        fun onCaps(n: Network, caps: NetworkCapabilities?) {
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                wifiNets.add(n)
                val rssi = caps.signalStrength
                val max = wm.maxSignalLevel.coerceAtLeast(1)
                wifiLevel = if (rssi == NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED) 3
                else (wm.calculateSignalLevel(rssi) * 3 + max / 2) / max
            }
            wifiOn = wifiNets.isNotEmpty()
        }
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    mobileData = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                    onCaps(network, caps)
                }
                override fun onLost(network: Network) {
                    wifiNets.remove(network); wifiOn = wifiNets.isNotEmpty(); mobileData = false
                }
            })
        }

        // Cellular signal
        val tm = c.getSystemService(TelephonyManager::class.java)
        hasSim = tm.simState == TelephonyManager.SIM_STATE_READY
        runCatching {
            tm.registerTelephonyCallback(c.mainExecutor, object : TelephonyCallback(),
                TelephonyCallback.SignalStrengthsListener {
                override fun onSignalStrengthsChanged(s: SignalStrength) {
                    cellLevel = s.level.coerceIn(0, 4)
                    hasSim = tm.simState == TelephonyManager.SIM_STATE_READY
                }
            })
        }
        runCatching { tm.signalStrength?.let { cellLevel = it.level.coerceIn(0, 4) } }
    }
}
