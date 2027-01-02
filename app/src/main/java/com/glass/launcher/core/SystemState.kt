package com.glass.launcher.core

import android.app.KeyguardManager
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
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.session.MediaController
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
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
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

data class MediaInfo(
    val title: String,
    val artist: String,
    val art: Bitmap?,
    val accentArgb: Int,
    val playing: Boolean,
    val pkg: String,
    val controller: MediaController?,
)

data class Flash(
    val kind: Int,
    val pkg: String,
    val title: String,
    val text: String,
    val icon: Drawable?,
    val appBadge: Drawable? = null,
    val intent: PendingIntent? = null,
    val notifKey: String = "",
    val extra: Int = 0,
    val colorArgb: Int = 0xFF30D158.toInt(),
    val stamp: Long = System.currentTimeMillis(),
) {
    companion object {
        const val NOTIF = 0
        const val CHARGING = 1
        const val UNPLUGGED = 2
        const val RINGER = 3
        const val HEADSET = 4
        const val TIMER_DONE = 5
        const val TORCH = 6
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
    var mobileType by mutableStateOf("4G")
    var airplane by mutableStateOf(false)
    var silent by mutableStateOf(false)
    var ringerMode by mutableIntStateOf(AudioManager.RINGER_MODE_NORMAL)
    var dnd by mutableStateOf(false)
    var torchOn by mutableStateOf(false)
    var hasTorch by mutableStateOf(false)
    var cameraInUse by mutableStateOf(false)     // true whenever any app opens a camera
    var micInUse by mutableStateOf(false)        // true whenever any app or call uses microphone
    var media by mutableStateOf<MediaInfo?>(null)
    var flash by mutableStateOf<Flash?>(null)

    // Foreground, lockscreen, notification shade, IME & game/fullscreen tracking
    var foregroundPkg by mutableStateOf("")
    var isForegroundGame by mutableStateOf(false)
    var systemStatusBarVisible by mutableStateOf(true)
    var keyguardLocked by mutableStateOf(false)
    var screenInteractive by mutableStateOf(true)
    var shadeOpen by mutableStateOf(false)
    var imeOpen by mutableStateOf(false)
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
    var appSbZ0 by mutableIntStateOf(0xFF101013.toInt())
    var appSbZ1 by mutableIntStateOf(0xFF101013.toInt())
    var appSbZ2 by mutableIntStateOf(0xFF101013.toInt())
    var appSbZ3 by mutableIntStateOf(0xFF101013.toInt())
    var appSbZ4 by mutableIntStateOf(0xFF101013.toInt())
    var appSbZ5 by mutableIntStateOf(0xFF101013.toInt())
    var appSbLegacyBar by mutableStateOf(false)

    /** Hysteresis deadband (0.45..0.56) prevents flickering on mid-grey backgrounds. */
    fun applyAppLuminance(
        topLum: Float,
        bottomLum: Float,
        zonesArgb: IntArray? = null,
        legacyDistinctBar: Boolean = false,
    ) {
        if (topLum >= 0f) {
            appTopLight = when {
                appTopLight && topLum < 0.45f -> false
                !appTopLight && topLum > 0.56f -> true
                else -> appTopLight
            }
        }
        if (bottomLum >= 0f) {
            appBottomLight = when {
                appBottomLight && bottomLum < 0.45f -> false
                !appBottomLight && bottomLum > 0.56f -> true
                else -> appBottomLight
            }
        }
        if (zonesArgb != null && zonesArgb.size >= 6) {
            appSbZ0 = zonesArgb[0]
            appSbZ1 = zonesArgb[1]
            appSbZ2 = zonesArgb[2]
            appSbZ3 = zonesArgb[3]
            appSbZ4 = zonesArgb[4]
            appSbZ5 = zonesArgb[5]
            appSbLegacyBar = legacyDistinctBar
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, _ -> })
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
        if (pi?.activities?.any { act -> val n = act?.name; n != null && enginePrefixes.any { n.startsWith(it) } } == true) return true
        return false
    }

    fun refreshKeyguard(ctx: Context) {
        keyguardLocked = runCatching {
            ctx.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        }.getOrDefault(false)
    }

    fun updateForeground(ctx: Context, pkg: String) {
        if (pkg.isBlank()) return
        foregroundPkg = pkg
        shadeOpen = false
        refreshKeyguard(ctx)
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
        val next = !torchOn
        if (runCatching { cm.setTorchMode(id, next) }.isSuccess && next) {
            flash = Flash(Flash.TORCH, "", "Torch", "", null, colorArgb = 0xFFFFE57F.toInt())
        }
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
        appTopLight = !systemDarkTheme
        val initSb = if (systemDarkTheme) 0xFF101013.toInt() else 0xFFFFFFFF.toInt()
        appSbZ0 = initSb; appSbZ1 = initSb; appSbZ2 = initSb; appSbZ3 = initSb; appSbZ4 = initSb; appSbZ5 = initSb
        refreshKeyguard(c)

        // Torch + Real-Time System-Wide Camera In-Use Privacy Monitor (zero permissions)
        runCatching {
            val cm = c.getSystemService(CameraManager::class.java)
            val validCameraIds = cm.cameraIdList.toSet()
            val openCameras = ConcurrentHashMap.newKeySet<String>()

            fun syncCameraLed() {
                cameraInUse = openCameras.any { id -> id in validCameraIds && !(torchOn && id == torchCamId) }
            }

            torchCamId = validCameraIds.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            hasTorch = torchCamId != null
            if (hasTorch) {
                cm.registerTorchCallback(object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                        if (cameraId == torchCamId) {
                            torchOn = enabled
                            syncCameraLed()
                        }
                    }
                }, null)
            }

            cm.registerAvailabilityCallback(c.mainExecutor, object : CameraManager.AvailabilityCallback() {
                override fun onCameraUnavailable(cameraId: String) {
                    if (cameraId in validCameraIds) {
                        openCameras.add(cameraId)
                        syncCameraLed()
                    }
                }
                override fun onCameraAvailable(cameraId: String) {
                    openCameras.remove(cameraId)
                    syncCameraLed()
                }
            })
        }

        // Battery
        val batt = object : BroadcastReceiver() {
            override fun onReceive(context: Context, i: Intent) {
                val lvl = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100)
                val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                battery = (lvl * 100 / scale).coerceIn(0, 100)
                val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, 0)
                val nowCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    (status == BatteryManager.BATTERY_STATUS_FULL && i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
                if (nowCharging != charging && battReady) {
                    flash = Flash(
                        if (nowCharging) Flash.CHARGING else Flash.UNPLUGGED,
                        "", "", "", null,
                        colorArgb = if (nowCharging) 0xFF30D158.toInt() else 0xFFFF9F0A.toInt()
                    )
                }
                charging = nowCharging
                battReady = true
            }
        }
        ContextCompat.registerReceiver(c, batt, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)

        // Power save / airplane / ringer / DND / screen lock-unlock / Wi-Fi toggle
        val pm = c.getSystemService(android.os.PowerManager::class.java)
        val am = c.getSystemService(AudioManager::class.java)
        val nm = c.getSystemService(NotificationManager::class.java)
        val wm = c.getSystemService(WifiManager::class.java)

        // Real-Time System-Wide Microphone In-Use Privacy Monitor (apps + phone/VoIP calls, zero permissions)
        runCatching {
            var activeRec = false
            var activeCall = false
            fun hasLiveRec(configs: List<AudioRecordingConfiguration>?): Boolean =
                configs?.any { !it.isClientSilenced && it.clientAudioSource != MediaRecorder.AudioSource.REMOTE_SUBMIX } == true
            fun isCallMode(m: Int): Boolean =
                m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION

            activeRec = hasLiveRec(runCatching { am.activeRecordingConfigurations }.getOrNull())
            activeCall = isCallMode(runCatching { am.mode }.getOrDefault(AudioManager.MODE_NORMAL))
            micInUse = activeRec || activeCall

            am.registerAudioRecordingCallback(object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                    activeRec = hasLiveRec(configs)
                    micInUse = activeRec || activeCall
                }
            }, null)

            am.addOnModeChangedListener(c.mainExecutor) { mode ->
                activeCall = isCallMode(mode)
                micInUse = activeRec || activeCall
            }
        }

        fun refreshMisc(action: String? = null) {
            refreshKeyguard(c)
            screenInteractive = pm.isInteractive
            powerSave = pm.isPowerSaveMode
            airplane = Settings.Global.getInt(c.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
            if (airplane || !wm.isWifiEnabled) {
                wifiOn = false
                wifiLevel = 0
            }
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
                        "", null, extra = if (dnd) 3 else 2,
                        colorArgb = if (dnd) 0xFF7D7AFF.toInt() else 0xFF30D158.toInt()
                    )
                } else if (action == AudioManager.RINGER_MODE_CHANGED_ACTION && ringerMode != prevRinger) {
                    val (label, code, col) = when (ringerMode) {
                        AudioManager.RINGER_MODE_SILENT -> Triple(tr("Silent", "صامت"), 0, 0xFFFF453A.toInt())
                        AudioManager.RINGER_MODE_VIBRATE -> Triple(tr("Vibrate", "اهتزاز"), 1, 0xFFFF9F0A.toInt())
                        else -> Triple(tr("Ring", "رنين"), 2, 0xFF30D158.toInt())
                    }
                    flash = Flash(Flash.RINGER, "", label, "", null, extra = code, colorArgb = col)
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
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }, ContextCompat.RECEIVER_EXPORTED)

        // Headphones / Bluetooth audio device popup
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
                    flash = Flash(Flash.HEADSET, "", name, tr("Connected", "متصل"), null, colorArgb = 0xFF64D2FF.toInt())
                }
            }, null)
        }

        // Accurate Wi-Fi + Mobile Data state (clears Wi-Fi immediately on cellular switch!)
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val activeWifiNets = ConcurrentHashMap<Network, Int>()

        fun syncWifiState() {
            if (!wm.isWifiEnabled || airplane) {
                activeWifiNets.clear()
                wifiOn = false
                wifiLevel = 0
            } else {
                wifiOn = activeWifiNets.isNotEmpty()
                wifiLevel = activeWifiNets.values.maxOrNull() ?: 0
            }
        }

        // Dedicated Wi-Fi transport tracker (catches captive-portal / local Wi-Fi AND instant Wi-Fi loss)
        runCatching {
            val wifiReq = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            cm.registerNetworkCallback(wifiReq, object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        val rssi = caps.signalStrength
                        val max = wm.maxSignalLevel.coerceAtLeast(1)
                        val lvl = if (rssi == NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED) 3
                        else ((wm.calculateSignalLevel(rssi) * 3 + max / 2) / max).coerceIn(1, 3)
                        activeWifiNets[network] = lvl
                    } else {
                        activeWifiNets.remove(network)
                    }
                    syncWifiState()
                }
                override fun onLost(network: Network) {
                    activeWifiNets.remove(network)
                    syncWifiState()
                }
            })
        }

        // Default active data network tracker
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    val isCell = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                    mobileData = isCell && !isWifi
                    if (!isWifi && !wm.isWifiEnabled) {
                        activeWifiNets.clear()
                        syncWifiState()
                    }
                }
                override fun onLost(network: Network) {
                    mobileData = false
                    activeWifiNets.remove(network)
                    syncWifiState()
                }
            })
        }

        // Cellular signal & network generation (5G / LTE / 4G / 3G)
        val tm = c.getSystemService(TelephonyManager::class.java)
        hasSim = tm.simState == TelephonyManager.SIM_STATE_READY
        runCatching {
            tm.registerTelephonyCallback(
                c.mainExecutor,
                object : TelephonyCallback(),
                    TelephonyCallback.SignalStrengthsListener,
                    TelephonyCallback.DisplayInfoListener {
                    override fun onSignalStrengthsChanged(s: SignalStrength) {
                        cellLevel = s.level.coerceIn(0, 4)
                        hasSim = tm.simState == TelephonyManager.SIM_STATE_READY
                    }
                    override fun onDisplayInfoChanged(info: TelephonyDisplayInfo) {
                        val ov = info.overrideNetworkType
                        mobileType = when {
                            ov == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA ||
                                ov == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED ||
                                info.networkType == TelephonyManager.NETWORK_TYPE_NR -> "5G"
                            info.networkType == TelephonyManager.NETWORK_TYPE_LTE ||
                                ov == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA ||
                                ov == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO -> "4G"
                            info.networkType == TelephonyManager.NETWORK_TYPE_HSPAP ||
                                info.networkType == TelephonyManager.NETWORK_TYPE_HSPA ||
                                info.networkType == TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
                            info.networkType == TelephonyManager.NETWORK_TYPE_EDGE ||
                                info.networkType == TelephonyManager.NETWORK_TYPE_GPRS -> "E"
                            else -> "4G"
                        }
                    }
                }
            )
        }.onFailure {
            // Fallback without DisplayInfoListener if carrier restricts display info
            runCatching {
                tm.registerTelephonyCallback(
                    c.mainExecutor,
                    object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
                        override fun onSignalStrengthsChanged(s: SignalStrength) {
                            cellLevel = s.level.coerceIn(0, 4)
                            hasSim = tm.simState == TelephonyManager.SIM_STATE_READY
                        }
                    }
                )
            }
        }
        runCatching { tm.signalStrength?.let { cellLevel = it.level.coerceIn(0, 4) } }
    }
}
