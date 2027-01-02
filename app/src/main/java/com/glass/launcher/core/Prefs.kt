package com.glass.launcher.core

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import java.util.Locale
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** Arabic / English helper – picks text by the phone language. */
fun tr(en: String, ar: String): String =
    if (Locale.getDefault().language == "ar") ar else en

/**
 * Every customization lives here. Values are SharedPreferences backed by Compose
 * state, so the launcher, the settings and the overlay service react instantly.
 */
object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(c: Context) {
        if (!::sp.isInitialized) {
            sp = c.getSharedPreferences("glass", Context.MODE_PRIVATE)
            if (!sp.getBoolean("migratedV2", false)) {
                sp.edit()
                    .putBoolean("sbOverlayApps", true)
                    .putInt("sbOverlayBg", 0)
                    .putBoolean("sbHideGames", true)
                    .putBoolean("sbHideFull", true)
                    .putInt("columns", 4)
                    .putBoolean("showLabels", true)
                    .putFloat("iconSize", 60f)
                    .putFloat("gridSideMargin", 26f)
                    .putFloat("gridTopPad", 18f)
                    .putFloat("gridRowGap", 14f)
                    .putFloat("dockBottom", 12f)
                    .putBoolean("migratedV2", true)
                    .apply()
            }
        }
    }

    private abstract class P<T>(val key: String, val def: T) : ReadWriteProperty<Any?, T> {
        private var st: MutableState<T>? = null
        abstract fun read(): T
        abstract fun write(v: T)
        private fun state(): MutableState<T> = st ?: mutableStateOf(read()).also { st = it }
        override fun getValue(thisRef: Any?, property: KProperty<*>): T = state().value
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
            state().value = value; write(value)
        }
    }

    private fun int(k: String, d: Int): ReadWriteProperty<Any?, Int> = object : P<Int>(k, d) {
        override fun read() = sp.getInt(key, def)
        override fun write(v: Int) = sp.edit().putInt(key, v).apply()
    }
    private fun float(k: String, d: Float): ReadWriteProperty<Any?, Float> = object : P<Float>(k, d) {
        override fun read() = sp.getFloat(key, def)
        override fun write(v: Float) = sp.edit().putFloat(key, v).apply()
    }
    private fun bool(k: String, d: Boolean): ReadWriteProperty<Any?, Boolean> = object : P<Boolean>(k, d) {
        override fun read() = sp.getBoolean(key, def)
        override fun write(v: Boolean) = sp.edit().putBoolean(key, v).apply()
    }
    private fun list(k: String, d: List<String> = emptyList()): ReadWriteProperty<Any?, List<String>> =
        object : P<List<String>>(k, d) {
            override fun read(): List<String> {
                val raw = sp.getString(key, null) ?: return def
                return if (raw.isBlank()) emptyList() else raw.split('|').filter { it.isNotBlank() }
            }
            override fun write(v: List<String>) = sp.edit().putString(key, v.joinToString("|")).apply()
        }

    // ---------- Appearance & Animations ----------
    var themeMode by int("themeMode", 0)          // 0 auto, 1 light, 2 dark
    var accent by int("accent", 0xFF0A84FF.toInt())
    var wallpaper by int("wallpaper", 0)          // index of built-in, -1 = custom photo
    var wallpaperDim by float("wallpaperDim", 0.08f)
    var haptics by bool("haptics", true)
    var iosAnimations by bool("iosAnim", true)
    var animSpeed by float("animSpeed", 1f)

    // ---------- Liquid Glass ----------
    var glassBlur by float("glassBlur", 26f)      // blur radius
    var glassTint by float("glassTint", 0.16f)    // tint opacity
    var glassHighlight by float("glassHighlight", 0.65f) // specular edge
    var glassSaturation by float("glassSat", 1.35f)

    // ---------- Icons & iOS Grid ----------
    var iconSize by float("iconSize", 60f)
    var iconShape by int("iconShape", 0)          // 0 squircle, 1 circle, 2 rounded, 3 teardrop, 4 square
    var iconStyle by int("iconStyle", 0)          // 0 default, 1 dark, 2 tinted, 3 clear glass
    var showLabels by bool("showLabels", true)
    var labelSize by float("labelSize", 11.5f)
    var columns by int("columns", 4)
    var rows by int("rows", 6)
    var gridSideMargin by float("gridSideMargin", 26f) // outer screen horizontal padding (iPhone exact)
    var gridTopPadding by float("gridTopPad", 18f)     // clearance below status bar / Dynamic Island
    var gridRowGap by float("gridRowGap", 14f)         // vertical gap between rows
    var dockBottomMargin by float("dockBottom", 12f)   // bottom margin under Dock

    // ---------- Home ----------
    var clockWidget by bool("clockWidget", true)
    var batteryWidget by bool("batteryWidget", true)
    var dockEnabled by bool("dockEnabled", true)
    var dockCount by int("dockCount", 4)
    var searchPill by bool("searchPill", true)
    var appLibrary by bool("appLibrary", true)
    var homeApps by list("homeApps")
    var dockApps by list("dockApps")
    var hiddenApps by list("hiddenApps")
    var removedApps by list("removedApps")       // removed from Home, still in App Library
    fun removedFromHome() = removedApps
    var launchCounts by list("launchCounts")      // "key=count"
    var initialized by bool("initialized", false)

    // ---------- Status bar ----------
    val allSbTokens = listOf("time", "silent", "cell", "wifi", "battery")
    var sbEnabled by bool("sbEnabled", true)
    var sbOverlayApps by bool("sbOverlayApps", true)  // system-wide transparent by default
    var sbOverlayBg by int("sbOverlayBg", 0)          // 0 transparent, 1 black, 2 glass
    var sbHideSystemIcons by bool("sbHideSysIcons", true) // smart feathered fading mask over system notif icons
    var sbFadeSpread by float("sbFadeSpread", 20f)    // soft vertical fade-out tail in dp (8..34)
    var sbColorMode by int("sbColorMode", 0)          // 0 smart auto (luminance), 1 white, 2 dark
    var sbNumeralMode by int("sbNumerals", 0)         // 0 auto by locale, 1 iOS English (9:41), 2 iOS Arabic (٩:٤١)
    var sbHideInGames by bool("sbHideGames", true)    // auto-hide when launching a game
    var sbHideFullscreen by bool("sbHideFull", true)  // auto-hide in fullscreen immersive apps/games
    var gamePackages by list("gamePkgs")              // "pkg" = force game, "!pkg" = exclude
    var sbTime by bool("sbTime", true)
    var sbCell by bool("sbCell", true)
    var sbWifi by bool("sbWifi", true)
    var sbBattery by bool("sbBattery", true)
    var sbPercent by int("sbPercent", 1)              // 0 hidden, 1 inside icon, 2 beside icon
    var sbBoldTime by bool("sbBoldTime", true)
    var sb24h by bool("sb24h", false)
    var sbSilent by bool("sbSilent", true)
    var sbScale by float("sbScale", 1f)
    var sbSidePadding by float("sbSidePad", 22f)
    var sbIslandGap by float("sbIslandGap", 16f)      // gap around Dynamic Island
    var sbIconSpacing by float("sbIconGap", 5f)       // gap between status bar icons
    var sbWingAlign by int("sbWingAlign", 0)          // 0 centered, 1 outer edges, 2 near island
    var sbOffsetX by float("sbOffX", 0f)              // horizontal nudge (-24..+24 dp)
    var sbOffsetY by float("sbOffY", 0f)              // vertical nudge (-12..+12 dp)
    var sbLeftItems by list("sbLeftItems", listOf("time"))
    var sbRightItems by list("sbRightItems", listOf("silent", "cell", "wifi", "battery"))

    fun applySbLayoutPreset(preset: Int) {
        when (preset) {
            // 0: Classic iOS (Clock Left, Icons Right)
            0 -> {
                sbLeftItems = listOf("time")
                sbRightItems = listOf("silent", "cell", "wifi", "battery")
            }
            // 1: Arabic iOS RTL (Icons Left, Clock Right)
            1 -> {
                sbLeftItems = listOf("battery", "wifi", "cell", "silent")
                sbRightItems = listOf("time")
            }
            // 2: Balanced Split (Clock + Silent Left, Signal + Wi-Fi + Battery Right)
            2 -> {
                sbLeftItems = listOf("time", "silent")
                sbRightItems = listOf("cell", "wifi", "battery")
            }
        }
    }

    fun moveSbItemSide(token: String) {
        ensureSbPartition()
        if (token in sbLeftItems) {
            sbLeftItems = sbLeftItems - token
            sbRightItems = listOf(token) + sbRightItems
        } else {
            sbRightItems = sbRightItems - token
            sbLeftItems = sbLeftItems + token
        }
    }

    fun reorderSbItem(token: String, delta: Int) {
        ensureSbPartition()
        fun shift(items: List<String>): List<String> {
            val idx = items.indexOf(token)
            if (idx < 0) return items
            val target = (idx + delta).coerceIn(0, items.lastIndex)
            if (target == idx) return items
            val m = items.toMutableList()
            val t = m.removeAt(idx)
            m.add(target, t)
            return m
        }
        if (token in sbLeftItems) sbLeftItems = shift(sbLeftItems)
        else sbRightItems = shift(sbRightItems)
    }

    fun ensureSbPartition() {
        val left = sbLeftItems.filter { it in allSbTokens }.distinct()
        val right = sbRightItems.filter { it in allSbTokens && it !in left }.distinct()
        val missing = allSbTokens.filter { it !in left && it !in right }
        if (left != sbLeftItems) sbLeftItems = left
        if (right + missing != sbRightItems) sbRightItems = right + missing
    }

    // ---------- Dynamic Island ----------
    var islandEnabled by bool("islandEnabled", true)
    var islandIdle by bool("islandIdle", true)
    var islandAutoCutout by bool("islandAuto", true)
    var islandHideInGames by bool("islandHideGames", false)
    var islandWidth by float("islandWidth", 120f)
    var islandHeight by float("islandHeight", 35f)
    var islandX by float("islandX", 0f)
    var islandY by float("islandY", 0f)
    var islandGlow by bool("islandGlow", true)
    var islandGlowSpread by float("islandGlowSpread", 28f)      // dp diffusion spread
    var islandGlowIntensity by float("islandGlowInt", 0.88f)    // 0.3..1.0 optical brightness
    var islandMicroGlyph by bool("islandMicroGlyph", true)      // subtle mini glyph inside pill
    var islandCamLed by bool("islandCamLed", true)              // green LED when camera in use
    var islandMicLed by bool("islandMicLed", true)              // orange LED when mic in use
    var islandLedSize by float("islandLedSize", 6f)             // 4..9 dp privacy LED size
    var islandTapAction by int("islandTapAct", 0)               // 0 torch, 1 ringer, 2 notifs, 3 lock, 4 none
    var islandSwipeAction by int("islandSwipeAct", 0)           // 0 ringer, 1 quick settings, 2 none
    var islandCharging by bool("islandCharging", true)
    var islandMedia by bool("islandMedia", true)
    var islandNotifs by bool("islandNotifs", true)
    var islandRinger by bool("islandRinger", true)
    var islandHeadset by bool("islandHeadset", true)
    var islandDuration by float("islandDuration", 4.2f)

    // ---------- Navigation bar ----------
    var navEnabled by bool("navEnabled", true)
    var navStyle by int("navStyle", 0)            // 0 pill, 1 glass pill, 2 buttons
    var navWidth by float("navWidth", 134f)
    var navThickness by float("navThickness", 5f)
    var navOpacity by float("navOpacity", 0.9f)
    var navColor by int("navColor", 0)            // 0 auto, 1 light, 2 dark
    var navZone by float("navZone", 22f)
    var navBottom by float("navBottom", 6f)
    var navSideSwipe by int("navSideSwipe", 0)    // 0 back, 1 previous app, 2 none
    var navDoubleTap by int("navDoubleTap", 1)    // 0 none, 1 lock, 2 notifications, 3 quick settings
    var navLongPress by int("navLongPress", 3)    // 0 none, 1 recents, 2 notifications, 3 power menu

    fun applyIphoneSpacingPreset() {
        columns = 4
        rows = 6
        iconSize = 60f
        gridSideMargin = 26f
        gridTopPadding = 18f
        gridRowGap = 14f
        dockBottomMargin = 12f
        showLabels = true
        labelSize = 11.5f
    }

    // helpers
    fun launchCount(key: String): Int =
        launchCounts.firstOrNull { it.startsWith("$key=") }?.substringAfter('=')?.toIntOrNull() ?: 0

    fun bumpLaunch(key: String) {
        val n = launchCount(key) + 1
        launchCounts = (launchCounts.filterNot { it.startsWith("$key=") } + "$key=$n")
            .sortedByDescending { it.substringAfter('=').toIntOrNull() ?: 0 }.take(40)
    }
}
