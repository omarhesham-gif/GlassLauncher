package com.glass.launcher.core

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.media.session.MediaController
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.provider.Settings
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

data class MediaInfo(
    val title: String, val artist: String, val art: Bitmap?, val playing: Boolean,
    val pkg: String, val controller: MediaController?
)

data class Flash(
    val kind: Int, val pkg: String, val title: String, val text: String,
    val icon: Drawable?, val stamp: Long = System.currentTimeMillis()
) {
    companion object { const val NOTIF = 0; const val CHARGING = 1; const val UNPLUGGED = 2 }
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
    var dnd by mutableStateOf(false)
    var media by mutableStateOf<MediaInfo?>(null)
    var flash by mutableStateOf<Flash?>(null)
    var foregroundPkg by mutableStateOf("")
    var overlayRunning by mutableStateOf(false)
    var wallpaperDarkTop by mutableStateOf(true) // true -> wallpaper top is dark -> white icons

    private var started = false

    fun start(ctx: Context) {
        if (started) return
        started = true
        val c = ctx.applicationContext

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
                if (nowCharging != charging && started2) {
                    flash = Flash(if (nowCharging) Flash.CHARGING else Flash.UNPLUGGED, "", "", "", null)
                }
                charging = nowCharging
                started2 = true
            }
        }
        ContextCompat.registerReceiver(c, batt, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)

        // Power save / airplane / ringer / DND
        val pm = c.getSystemService(android.os.PowerManager::class.java)
        val am = c.getSystemService(AudioManager::class.java)
        val nm = c.getSystemService(NotificationManager::class.java)
        fun refreshMisc() {
            powerSave = pm.isPowerSaveMode
            airplane = Settings.Global.getInt(c.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
            silent = am.ringerMode != AudioManager.RINGER_MODE_NORMAL
            dnd = nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
        }
        refreshMisc()
        val misc = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = refreshMisc()
        }
        ContextCompat.registerReceiver(c, misc, IntentFilter().apply {
            addAction(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        }, ContextCompat.RECEIVER_EXPORTED)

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

    private var started2 = false
}
