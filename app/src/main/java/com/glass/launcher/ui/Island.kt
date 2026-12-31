package com.glass.launcher.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.glass.launcher.core.Flash
import com.glass.launcher.core.MediaInfo
import com.glass.launcher.core.Prefs
import com.glass.launcher.core.SystemState
import com.glass.launcher.core.tr
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

object IslandAnchor {
    const val TOP = 0     // Portrait (ROTATION_0)
    const val LEFT = 1    // Landscape 90° (camera on physical left edge)
    const val RIGHT = 2   // Landscape 270° (camera on physical right edge)
    const val BOTTOM = 3  // Upside-down 180°
}

private enum class Mode {
    HIDDEN, IDLE, MEDIA, TIMER, TORCH, CHARGING, RINGER, HEADSET, TIMER_DONE, NOTIF, EXPANDED
}

private val IosAmber = Color(0xFFFF9F0A)
private val IosIndigo = Color(0xFF5E5CE6)

/**
 * Interactive Dynamic Island:
 * - Tracks physical punch-hole camera in both Portrait (horizontal pill) and Landscape (vertical edge pill).
 * - Elastic touch bounce, swipe-to-dismiss/collapse, swipe-to-switch tabs (Media <-> Control Hub & Live Timer).
 * - Scrubbable music seek bar, app launcher on art/notification tap, Flashlight, Ringer, Live Timer, Lock/Screenshot.
 */
@Composable
fun DynamicIsland(
    anchor: Int = IslandAnchor.TOP,
    onTarget: (Dp, Dp) -> Unit = { _, _ -> },
    onGlobalAction: (Int) -> Unit = {},
    onOpenSettings: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val cfg = LocalConfiguration.current
    val screenW = cfg.screenWidthDp.dp
    val sideAnchored = anchor == IslandAnchor.LEFT || anchor == IslandAnchor.RIGHT

    var expanded by remember { mutableStateOf(false) }
    var hubTab by remember { mutableIntStateOf(0) } // 0 = auto/media, 1 = controls
    var showTimerChips by remember { mutableStateOf(false) }
    var tucked by remember { mutableStateOf(false) }
    var showFlash by remember { mutableStateOf<Flash?>(null) }
    var pressed by remember { mutableStateOf(false) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }

    val flash = SystemState.flash
    val media = SystemState.media?.takeIf { Prefs.islandMedia }
    val timerActive = SystemState.timerTotalSec > 0

    // Reset tuck if new activity starts
    LaunchedEffect(media?.title, timerActive, SystemState.torchOn) { tucked = false }

    LaunchedEffect(flash) {
        val f = flash ?: return@LaunchedEffect
        val allowed = when (f.kind) {
            Flash.NOTIF -> Prefs.islandNotifs
            Flash.CHARGING -> Prefs.islandCharging
            Flash.RINGER -> Prefs.islandRinger
            Flash.HEADSET -> Prefs.islandHeadset
            Flash.TIMER_DONE -> true
            else -> false
        }
        if (allowed && System.currentTimeMillis() - f.stamp < 3000) {
            showFlash = f; haptic(view)
            val ms = when (f.kind) {
                Flash.RINGER -> 2200L
                Flash.CHARGING, Flash.HEADSET -> 2800L
                Flash.TIMER_DONE -> 6000L
                else -> (Prefs.islandDuration * 1000f).toLong()
            }
            delay(ms)
            if (showFlash === f) showFlash = null
        }
    }

    // Auto-collapse expanded island after 10s of no interaction (unless timer chips open)
    var lastTouch by remember { mutableStateOf(0L) }
    LaunchedEffect(expanded, lastTouch) {
        if (expanded) {
            delay(10_000L)
            expanded = false
            showTimerChips = false
        }
    }

    val hideForGame = Prefs.islandHideInGames && SystemState.isForegroundGame && !expanded && showFlash == null
    val mode = when {
        hideForGame -> Mode.HIDDEN
        expanded -> Mode.EXPANDED
        showFlash?.kind == Flash.NOTIF -> Mode.NOTIF
        showFlash?.kind == Flash.TIMER_DONE -> Mode.TIMER_DONE
        showFlash?.kind == Flash.RINGER -> Mode.RINGER
        showFlash?.kind == Flash.HEADSET -> Mode.HEADSET
        showFlash?.kind == Flash.CHARGING -> Mode.CHARGING
        !tucked && media != null && media.playing -> Mode.MEDIA
        !tucked && timerActive -> Mode.TIMER
        !tucked && SystemState.torchOn -> Mode.TORCH
        Prefs.islandIdle -> Mode.IDLE
        else -> Mode.HIDDEN
    }

    val bw = Prefs.islandWidth.dp
    val bh = Prefs.islandHeight.dp
    val cardW = if (sideAnchored) minOf(screenW - 36.dp, 344.dp) else minOf(screenW - 22.dp, 392.dp)
    val activeTab = if (media != null && hubTab == 0) 0 else 1

    val (tw, th) = when (mode) {
        Mode.HIDDEN -> bh to bh
        Mode.IDLE -> if (sideAnchored) bh to bw else bw to bh
        Mode.MEDIA -> if (sideAnchored) (bh + 4.dp) to (bw + 56.dp) else (bw + 88.dp) to bh
        Mode.TIMER -> if (sideAnchored) (bh + 4.dp) to (bw + 52.dp) else (bw + 82.dp) to bh
        Mode.TORCH -> if (sideAnchored) (bh + 2.dp) to (bw + 38.dp) else (bw + 58.dp) to bh
        Mode.CHARGING -> minOf(cardW, bw + 150.dp) to (bh + 4.dp)
        Mode.RINGER -> minOf(cardW, bw + 132.dp) to (bh + 4.dp)
        Mode.HEADSET -> minOf(cardW, bw + 156.dp) to (bh + 6.dp)
        Mode.TIMER_DONE -> minOf(cardW, bw + 168.dp) to 48.dp
        Mode.NOTIF -> cardW to 76.dp
        Mode.EXPANDED -> cardW to (if (activeTab == 0) 184.dp else if (showTimerChips) 196.dp else 164.dp)
    }

    LaunchedEffect(tw, th) { onTarget(tw, th) }

    val sizeSpring = spring<Dp>(dampingRatio = 0.70f, stiffness = 400f)
    val w by animateDpAsState(tw, sizeSpring, label = "iw")
    val h by animateDpAsState(th, sizeSpring, label = "ih")
    val a by animateFloatAsState(if (mode == Mode.HIDDEN) 0f else 1f, tween(220), label = "ia")
    val pressScale by animateFloatAsState(
        targetValue = when {
            pressed && !expanded -> 1.05f
            pressed && expanded -> 0.985f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 500f),
        label = "ipress"
    )
    val bounceX by animateFloatAsState(dragX * 0.16f, spring(0.6f, 450f), label = "dx")
    val bounceY by animateFloatAsState(dragY * 0.16f, spring(0.6f, 450f), label = "dy")
    val radius = minOf(w / 2, h / 2, 38.dp)

    Box(
        Modifier
            .size(w, h)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
                translationX = bounceX
                translationY = bounceY
            }
            .alpha(a)
            .clip(RoundedCornerShape(radius))
            .background(Color.Black)
            .border(0.6.dp, Color.White.copy(alpha = if (expanded) 0.16f else 0.08f), RoundedCornerShape(radius))
            .pointerInput(mode, media != null) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        lastTouch = SystemClock.uptimeMillis()
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = {
                        haptic(view)
                        lastTouch = SystemClock.uptimeMillis()
                        when (mode) {
                            Mode.NOTIF -> {
                                val f = showFlash
                                showFlash = null
                                openFlashTarget(ctx, f)
                            }
                            Mode.TIMER_DONE -> showFlash = null
                            Mode.EXPANDED -> Unit // inner controls handle taps
                            else -> {
                                hubTab = if (media != null) 0 else 1
                                expanded = true
                            }
                        }
                    },
                    onLongPress = {
                        haptic(view, true)
                        lastTouch = SystemClock.uptimeMillis()
                        if (!expanded) {
                            hubTab = if (media != null) 0 else 1
                            expanded = true
                        } else {
                            expanded = false
                            onOpenSettings()
                        }
                    }
                )
            }
            .pointerInput(mode, media != null) {
                var sumX = 0f
                var sumY = 0f
                detectDragGestures(
                    onDragStart = { sumX = 0f; sumY = 0f; lastTouch = SystemClock.uptimeMillis() },
                    onDragEnd = {
                        val thPx = 36.dp.toPx()
                        when {
                            // Swipe up (or back toward bezel in landscape) collapses / dismisses
                            sumY < -thPx || (anchor == IslandAnchor.LEFT && sumX < -thPx) || (anchor == IslandAnchor.RIGHT && sumX > thPx) -> {
                                haptic(view)
                                if (showFlash != null) showFlash = null
                                else if (expanded) { expanded = false; showTimerChips = false }
                                else tucked = !tucked
                            }
                            // Swipe down on compact expands!
                            !expanded && sumY > thPx -> {
                                haptic(view)
                                hubTab = if (media != null) 0 else 1
                                expanded = true
                            }
                            // Horizontal swipe switches tabs when expanded, or tucks/dismisses when compact
                            abs(sumX) > thPx -> {
                                haptic(view)
                                if (showFlash != null) showFlash = null
                                else if (expanded && media != null) hubTab = if (hubTab == 0) 1 else 0
                                else if (!expanded) tucked = !tucked
                            }
                        }
                        dragX = 0f; dragY = 0f
                    },
                    onDragCancel = { dragX = 0f; dragY = 0f },
                    onDrag = { ch, d ->
                        ch.consume()
                        sumX += d.x; sumY += d.y
                        dragX = sumX.coerceIn(-120f, 120f)
                        dragY = sumY.coerceIn(-100f, 100f)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = mode,
            transitionSpec = {
                (fadeIn(tween(200, 50)) + scaleIn(spring(0.76f, 440f), 0.88f)) togetherWith fadeOut(tween(90))
            },
            label = "islandMode"
        ) { m ->
            when (m) {
                Mode.MEDIA -> media?.let { CompactMedia(it.art, it.playing, sideAnchored) }
                Mode.TIMER -> CompactTimer(sideAnchored)
                Mode.TORCH -> CompactTorch(sideAnchored) { haptic(view); SystemState.toggleTorch(ctx) }
                Mode.CHARGING -> CompactCharging()
                Mode.RINGER -> showFlash?.let { CompactRinger(it) }
                Mode.HEADSET -> showFlash?.let { CompactHeadset(it) }
                Mode.TIMER_DONE -> CompactTimerDone { showFlash = null }
                Mode.NOTIF -> showFlash?.let { NotifContent(it) }
                Mode.EXPANDED -> ExpandedHub(
                    media = media,
                    activeTab = activeTab,
                    onSwitchTab = { haptic(view); hubTab = it },
                    showTimerChips = showTimerChips,
                    onToggleTimerChips = { haptic(view); showTimerChips = !showTimerChips },
                    onCollapse = { haptic(view); expanded = false; showTimerChips = false },
                    onGlobalAction = { code -> expanded = false; onGlobalAction(code) },
                    onOpenSettings = { expanded = false; onOpenSettings() },
                )
                else -> IdleAccentDots(tucked && (media?.playing == true || timerActive || SystemState.torchOn))
            }
        }
    }
}

private fun openFlashTarget(ctx: Context, f: Flash?) {
    if (f == null) return
    if (f.intent != null) {
        if (runCatching { f.intent.send() }.isSuccess) return
    }
    if (f.pkg.isNotBlank()) {
        runCatching {
            ctx.packageManager.getLaunchIntentForPackage(f.pkg)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ?.let(ctx::startActivity)
        }
    }
}

private fun launchPackage(ctx: Context, pkg: String) {
    if (pkg.isBlank()) return
    runCatching {
        ctx.packageManager.getLaunchIntentForPackage(pkg)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?.let(ctx::startActivity)
    }
}

private fun fmtSec(sec: Int): String {
    val m = sec / 60
    val s = sec % 60
    return "%d:%02d".format(m, s)
}

@Composable
private fun IdleAccentDots(hasTuckedActivity: Boolean) {
    Box(Modifier.fillMaxSize()) {
        if (hasTuckedActivity) {
            Box(
                Modifier.align(Alignment.CenterEnd).padding(end = 8.dp)
                    .size(6.dp).clip(CircleShape).background(IosAmber)
            )
        }
    }
}

// ------------------------------------------------------------------ Compact Live Activities
@Composable
private fun CompactMedia(art: Bitmap?, playing: Boolean, vertical: Boolean) {
    if (vertical) {
        Column(
            Modifier.fillMaxSize().padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Art(art, 23.dp, 7.dp)
            Waveform(artColor(art), playing)
        }
    } else {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Art(art, 23.dp, 7.dp)
            Spacer(Modifier.weight(1f))
            Waveform(artColor(art), playing)
            Spacer(Modifier.width(4.dp))
        }
    }
}

@Composable
private fun CompactTimer(vertical: Boolean) {
    val frac = if (SystemState.timerTotalSec > 0)
        (SystemState.timerRemainSec.toFloat() / SystemState.timerTotalSec).coerceIn(0f, 1f) else 0f
    if (vertical) {
        Column(
            Modifier.fillMaxSize().padding(vertical = 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            TimerRingGlyph(frac, 18.dp)
            Txt(fmtSec(SystemState.timerRemainSec), 10.5f, IosAmber, FontWeight.Bold, maxLines = 1)
        }
    } else {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TimerRingGlyph(frac, 19.dp)
            Spacer(Modifier.weight(1f))
            Txt(fmtSec(SystemState.timerRemainSec), 13.5f, IosAmber, FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
private fun TimerRingGlyph(frac: Float, size: Dp) = Canvas(Modifier.size(size)) {
    val sw = 2.4.dp.toPx()
    drawArc(IosAmber.copy(alpha = 0.28f), 0f, 360f, false, Offset(sw / 2, sw / 2), Size(this.size.width - sw, this.size.height - sw), style = Stroke(sw))
    drawArc(IosAmber, -90f, 360f * frac, false, Offset(sw / 2, sw / 2), Size(this.size.width - sw, this.size.height - sw), style = Stroke(sw, cap = StrokeCap.Round))
}

@Composable
private fun CompactTorch(vertical: Boolean, onToggle: () -> Unit) {
    if (vertical) {
        Column(
            Modifier.fillMaxSize().padding(vertical = 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            TorchIcon(BatteryYellow)
            Box(Modifier.size(8.dp).clip(CircleShape).background(BatteryYellow))
        }
    } else {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TorchIcon(BatteryYellow)
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.clip(CircleShape).background(BatteryYellow.copy(alpha = 0.22f))
                    .pressable(onClick = onToggle).padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Txt(tr("ON", "مضئ"), 10.5f, BatteryYellow, FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun CompactCharging() = Row(
    Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically
) {
    BoltIcon(IosGreen)
    Spacer(Modifier.width(6.dp))
    Txt(tr("Charging", "جارٍ الشحن"), 13.5f, Color.White, FontWeight.Medium)
    Spacer(Modifier.weight(1f))
    Txt("${SystemState.battery}%", 14f, IosGreen, FontWeight.SemiBold)
    Spacer(Modifier.width(6.dp))
    BatteryIcon(SystemState.battery, true, Color.White, false)
}

@Composable
private fun CompactRinger(f: Flash) {
    val (badgeCol, isSilent, isFocus) = when (f.extra) {
        0 -> Triple(BatteryRed, true, false)
        1 -> Triple(IosAmber, true, false)
        3 -> Triple(IosIndigo, false, true)
        else -> Triple(IosGreen, false, false)
    }
    Row(
        Modifier.fillMaxSize().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.height(23.dp).clip(CircleShape).background(badgeCol).padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            when {
                isFocus -> MoonIcon(Color.White)
                isSilent -> BellSlashIcon(Color.White)
                else -> BellIcon(Color.White)
            }
        }
        Spacer(Modifier.weight(1f))
        Txt(f.title, 13.5f, if (f.extra == 0) BatteryRed else Color.White, FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun CompactHeadset(f: Flash) = Row(
    Modifier.fillMaxSize().padding(horizontal = 14.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    HeadsetIcon(IosGreen)
    Spacer(Modifier.width(8.dp))
    Txt(f.title, 13f, Color.White, FontWeight.SemiBold, Modifier.weight(1f), maxLines = 1)
    Spacer(Modifier.width(8.dp))
    BatteryIcon(SystemState.battery, false, IosGreen, false)
}

@Composable
private fun CompactTimerDone(onDismiss: () -> Unit) = Row(
    Modifier.fillMaxSize().padding(horizontal = 14.dp).pressable(onClick = onDismiss),
    verticalAlignment = Alignment.CenterVertically
) {
    TimerRingGlyph(1f, 22.dp)
    Spacer(Modifier.width(10.dp))
    Txt(tr("Timer Done", "انتهى المؤقت"), 14.5f, IosAmber, FontWeight.Bold, Modifier.weight(1f))
    Box(Modifier.clip(CircleShape).background(IosAmber).padding(horizontal = 10.dp, vertical = 4.dp)) {
        Txt(tr("OK", "تم"), 12f, Color.Black, FontWeight.Bold)
    }
}

@Composable
private fun NotifContent(f: Flash) {
    val icon = remember(f) { runCatching { f.icon?.toBitmap(96, 96)?.asImageBitmap() }.getOrNull() }
    Row(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Image(icon, null, Modifier.size(44.dp).clip(Squircle))
        else Box(Modifier.size(44.dp).clip(Squircle).background(Accent), Alignment.Center) { BellIcon(Color.White) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(f.title, 15f, Color.White, FontWeight.SemiBold, Modifier.weight(1f), maxLines = 1)
                Spacer(Modifier.width(6.dp))
                Txt(tr("now", "الآن"), 11.5f, Color(0x88FFFFFF))
            }
            if (f.text.isNotBlank()) Txt(f.text, 13.5f, Color(0xCCFFFFFF), maxLines = 1)
        }
    }
}

// ------------------------------------------------------------------ Expanded Interactive Hub
@Composable
private fun ExpandedHub(
    media: MediaInfo?,
    activeTab: Int,
    onSwitchTab: (Int) -> Unit,
    showTimerChips: Boolean,
    onToggleTimerChips: () -> Unit,
    onCollapse: () -> Unit,
    onGlobalAction: (Int) -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (activeTab == 0 && media != null) {
                BigMedia(
                    m = media,
                    onSwitchControls = { onSwitchTab(1) },
                    onCollapse = onCollapse,
                )
            } else {
                ControlHub(
                    hasMedia = media != null,
                    onSwitchMedia = { onSwitchTab(0) },
                    showTimerChips = showTimerChips,
                    onToggleTimerChips = onToggleTimerChips,
                    onCollapse = onCollapse,
                    onGlobalAction = onGlobalAction,
                    onOpenSettings = onOpenSettings,
                )
            }
        }
        // Bottom grabber / page dots when media is active
        Row(
            Modifier.fillMaxWidth().padding(bottom = 7.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (media != null) {
                repeat(2) { idx ->
                    Box(
                        Modifier.padding(horizontal = 3.dp)
                            .size(if (activeTab == idx) 16.dp else 6.dp, 4.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = if (activeTab == idx) 0.75f else 0.25f))
                            .pressable { onSwitchTab(idx) }
                    )
                }
            } else {
                Box(
                    Modifier.size(32.dp, 4.dp).clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.28f))
                        .pressable(onClick = onCollapse)
                )
            }
        }
    }
}

@Composable
private fun ControlHub(
    hasMedia: Boolean,
    onSwitchMedia: () -> Unit,
    showTimerChips: Boolean,
    onToggleTimerChips: () -> Unit,
    onCollapse: () -> Unit,
    onGlobalAction: (Int) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val now = rememberNow()
    val timerActive = SystemState.timerTotalSec > 0

    Column(
        Modifier.fillMaxSize().padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Header row: Time & date + Battery + Media/Settings/Close chips
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Txt(timeText(now), 25f, Color.White, FontWeight.Bold)
                    Spacer(Modifier.width(8.dp))
                    Txt(
                        SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(now)),
                        12.5f,
                        Color(0x99FFFFFF),
                        modifier = Modifier.padding(bottom = 3.dp),
                        maxLines = 1
                    )
                }
            }
            if (hasMedia) {
                Box(
                    Modifier.height(28.dp).clip(CircleShape).background(IosGreen.copy(alpha = 0.22f))
                        .pressable(onClick = onSwitchMedia).padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) { Txt("♫", 13f, IosGreen, FontWeight.Bold) }
                Spacer(Modifier.width(6.dp))
            }
            Row(
                Modifier.height(28.dp).clip(CircleShape).background(Color(0x1FFFFFFF)).padding(horizontal = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Txt("${SystemState.battery}%", 12.5f, if (SystemState.charging) IosGreen else Color.White, FontWeight.SemiBold)
                Spacer(Modifier.width(5.dp))
                BatteryIcon(SystemState.battery, SystemState.charging, Color.White, false)
            }
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier.size(28.dp).clip(CircleShape).background(Color(0x24FFFFFF)).pressable(onClick = onOpenSettings),
                contentAlignment = Alignment.Center
            ) { Txt("⚙", 14f, Color.White) }
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier.size(28.dp).clip(CircleShape).background(Color(0x24FFFFFF)).pressable(onClick = onCollapse),
                contentAlignment = Alignment.Center
            ) { Txt("⌃", 14f, Color(0xCCFFFFFF), FontWeight.Bold) }
        }

        // Quick action pills: Flashlight, Ringer, Timer, Lock / Quick Settings
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. Flashlight
            val torch = SystemState.torchOn
            QuickPill(
                modifier = Modifier.weight(1f),
                active = torch,
                activeColor = BatteryYellow,
                label = tr("Torch", "الكشاف"),
                onClick = { haptic(view); SystemState.toggleTorch(ctx) }
            ) { TorchIcon(if (torch) Color.Black else Color.White) }

            // 2. Ringer / Silent
            val rm = SystemState.ringerMode
            val ringerLabel = when (rm) {
                AudioManager.RINGER_MODE_SILENT -> tr("Silent", "صامت")
                AudioManager.RINGER_MODE_VIBRATE -> tr("Vibrate", "اهتزاز")
                else -> tr("Ring", "رنين")
            }
            val ringerActive = rm != AudioManager.RINGER_MODE_NORMAL
            QuickPill(
                modifier = Modifier.weight(1f),
                active = ringerActive,
                activeColor = if (rm == AudioManager.RINGER_MODE_SILENT) BatteryRed else IosAmber,
                label = ringerLabel,
                onClick = { haptic(view); SystemState.cycleRinger(ctx) }
            ) {
                if (ringerActive) BellSlashIcon(Color.White) else BellIcon(Color.White)
            }

            // 3. Live Timer
            QuickPill(
                modifier = Modifier.weight(1f),
                active = timerActive || showTimerChips,
                activeColor = IosAmber,
                label = if (timerActive) fmtSec(SystemState.timerRemainSec) else tr("Timer", "مؤقت"),
                onClick = {
                    if (timerActive) { haptic(view); SystemState.togglePauseTimer(ctx) }
                    else onToggleTimerChips()
                },
                onLongClick = if (timerActive) ({ SystemState.cancelTimer() }) else null
            ) {
                TimerRingGlyph(
                    if (timerActive) SystemState.timerRemainSec.toFloat() / SystemState.timerTotalSec.coerceAtLeast(1) else 0.75f,
                    16.dp
                )
            }

            // 4. Lock Screen (tap) / Quick Settings (long-press)
            QuickPill(
                modifier = Modifier.weight(1f),
                active = false,
                activeColor = Accent,
                label = tr("Lock", "قفل"),
                onClick = { haptic(view); onGlobalAction(NavAction.LOCK) },
                onLongClick = { onGlobalAction(NavAction.QUICK) }
            ) { LockGlyph(Color.White) }
        }

        // Expandable Timer preset chips row
        if (showTimerChips || timerActive) {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (timerActive) {
                    Box(
                        Modifier.weight(1f).height(30.dp).clip(CircleShape)
                            .background(IosAmber.copy(alpha = 0.22f))
                            .pressable { haptic(view); SystemState.togglePauseTimer(ctx) },
                        contentAlignment = Alignment.Center
                    ) {
                        Txt(
                            if (SystemState.timerRunning) tr("Pause  ${fmtSec(SystemState.timerRemainSec)}", "إيقاف مؤقت  ${fmtSec(SystemState.timerRemainSec)}")
                            else tr("Resume  ${fmtSec(SystemState.timerRemainSec)}", "استئناف  ${fmtSec(SystemState.timerRemainSec)}"),
                            12.5f, IosAmber, FontWeight.SemiBold
                        )
                    }
                    Box(
                        Modifier.height(30.dp).clip(CircleShape).background(BatteryRed.copy(alpha = 0.24f))
                            .pressable { haptic(view); SystemState.cancelTimer() }.padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center
                    ) { Txt(tr("Cancel", "إلغاء"), 12.5f, BatteryRed, FontWeight.SemiBold) }
                } else {
                    listOf(1 to "1m", 3 to "3m", 5 to "5m", 10 to "10m", 15 to "15m").forEach { (mins, lbl) ->
                        Box(
                            Modifier.weight(1f).height(28.dp).clip(CircleShape)
                                .background(Color(0x24FFFFFF))
                                .pressable {
                                    haptic(view)
                                    SystemState.startTimer(ctx, mins * 60)
                                },
                            contentAlignment = Alignment.Center
                        ) { Txt(lbl, 12.5f, IosAmber, FontWeight.SemiBold) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallCircleBtn(@Suppress("UNUSED_PARAMETER") bg: Color, @Suppress("UNUSED_PARAMETER") onClick: () -> Unit) = Unit

@Composable
private fun QuickPill(
    modifier: Modifier,
    active: Boolean,
    activeColor: Color,
    label: String,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    val bg = when {
        active && activeColor == BatteryYellow -> BatteryYellow
        active -> activeColor.copy(alpha = 0.88f)
        else -> Color(0x22FFFFFF)
    }
    val fg = if (active && activeColor == BatteryYellow) Color.Black else Color.White
    Column(
        modifier.height(58.dp).clip(RoundedCornerShape(18.dp)).background(bg)
            .pressable(onLongClick = onLongClick, onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        icon()
        Txt(label, 11f, fg, FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun LockGlyph(color: Color) = Canvas(Modifier.size(13.dp, 15.dp)) {
    val w = size.width; val h = size.height
    val sw = 1.7.dp.toPx()
    drawArc(color, 180f, 180f, false, Offset(w * 0.22f, sw / 2), Size(w * 0.56f, h * 0.52f), style = Stroke(sw))
    drawRoundRect(color, Offset(w * 0.1f, h * 0.42f), Size(w * 0.8f, h * 0.56f), CornerRadius(3.dp.toPx()))
}

// ------------------------------------------------------------------ Interactive Media Player
@Composable
private fun BigMedia(
    m: MediaInfo,
    onSwitchControls: () -> Unit,
    onCollapse: () -> Unit,
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val tc = m.controller?.transportControls
    var scrubbing by remember { mutableStateOf(false) }
    var scrubFrac by remember { mutableFloatStateOf(0f) }

    val playback by produceState(Triple(0f, 0L, 0L), m) {
        while (true) {
            val st = m.controller?.playbackState
            val dur = m.controller?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
            if (st != null && dur > 0) {
                val pos = (st.position + if (st.state == PlaybackState.STATE_PLAYING)
                    ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong() else 0L)
                    .coerceIn(0L, dur)
                value = Triple((pos.toFloat() / dur).coerceIn(0f, 1f), pos / 1000L, (dur - pos) / 1000L)
            }
            delay(400L)
        }
    }
    val progress = if (scrubbing) scrubFrac else playback.first
    val durMs = m.controller?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L

    Column(
        Modifier.fillMaxSize().padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.pressable { haptic(view); onCollapse(); launchPackage(ctx, m.pkg) }) {
                Art(m.art, 52.dp, 12.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column(
                Modifier.weight(1f).pressable { haptic(view); onCollapse(); launchPackage(ctx, m.pkg) }
            ) {
                Txt(m.title, 15.5f, Color.White, FontWeight.SemiBold, maxLines = 1)
                Txt(m.artist, 13.5f, Color(0x99FFFFFF), maxLines = 1)
            }
            Spacer(Modifier.width(8.dp))
            Waveform(artColor(m.art), m.playing)
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(28.dp).clip(CircleShape).background(Color(0x22FFFFFF)).pressable(onClick = onSwitchControls),
                contentAlignment = Alignment.Center
            ) { Txt("⊞", 13f, Color.White) }
        }

        // Interactive scrubbable progress bar + timestamps
        var barW by remember { mutableFloatStateOf(1f) }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Txt(fmtSec(playback.second.toInt()), 11f, Color(0x88FFFFFF), FontWeight.Medium)
            Box(
                Modifier.weight(1f).height(20.dp)
                    .onGloballyPositioned { barW = it.size.width.toFloat().coerceAtLeast(1f) }
                    .pointerInput(durMs) {
                        if (durMs > 0L) {
                            detectTapGestures { o ->
                                val f = (o.x / barW).coerceIn(0f, 1f)
                                haptic(view)
                                tc?.seekTo((f * durMs).toLong())
                            }
                        }
                    }
                    .pointerInput(durMs) {
                        if (durMs > 0L) {
                            detectHorizontalDragGestures(
                                onDragStart = { o -> scrubbing = true; scrubFrac = (o.x / barW).coerceIn(0f, 1f) },
                                onDragEnd = {
                                    haptic(view)
                                    tc?.seekTo((scrubFrac * durMs).toLong())
                                    scrubbing = false
                                },
                                onDragCancel = { scrubbing = false },
                                onHorizontalDrag = { ch, _ ->
                                    ch.consume()
                                    scrubFrac = (ch.position.x / barW).coerceIn(0f, 1f)
                                }
                            )
                        }
                    },
                contentAlignment = Alignment.CenterStart
            ) {
                val trackH = if (scrubbing) 8.dp else 5.dp
                Box(Modifier.fillMaxWidth().height(trackH).clip(CircleShape).background(Color(0x33FFFFFF))) {
                    Box(Modifier.fillMaxWidth(progress).fillMaxHeight().clip(CircleShape).background(Color.White))
                }
            }
            Txt("-${fmtSec(playback.third.toInt())}", 11f, Color(0x88FFFFFF), FontWeight.Medium)
        }

        // Transport controls
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            MediaBtn(0) { haptic(view); tc?.skipToPrevious() }
            MediaBtn(if (m.playing) 1 else 2) { haptic(view); if (m.playing) tc?.pause() else tc?.play() }
            MediaBtn(3) { haptic(view); tc?.skipToNext() }
        }
    }
}

/** 0 previous, 1 pause, 2 play, 3 next – drawn like SF Symbols. */
@Composable
private fun MediaBtn(kind: Int, onClick: () -> Unit) = Box(
    Modifier.size(42.dp).pressable(onClick = onClick), contentAlignment = Alignment.Center
) {
    Canvas(Modifier.size(if (kind == 1 || kind == 2) 25.dp else 29.dp, 21.dp)) {
        val w = size.width; val hh = size.height
        fun tri(x: Float, tw: Float, right: Boolean) = drawPath(Path().apply {
            if (right) { moveTo(x, 0f); lineTo(x + tw, hh / 2); lineTo(x, hh) }
            else { moveTo(x + tw, 0f); lineTo(x, hh / 2); lineTo(x + tw, hh) }
            close()
        }, Color.White)
        when (kind) {
            0 -> { tri(0f, w / 2, false); tri(w / 2, w / 2, false) }
            3 -> { tri(0f, w / 2, true); tri(w / 2, w / 2, true) }
            2 -> tri(w * 0.1f, w * 0.8f, true)
            else -> {
                drawRoundRect(Color.White, Offset(w * 0.15f, 0f), Size(w * 0.24f, hh), CornerRadius(3f))
                drawRoundRect(Color.White, Offset(w * 0.61f, 0f), Size(w * 0.24f, hh), CornerRadius(3f))
            }
        }
    }
}

@Composable
private fun Art(art: Bitmap?, s: Dp, r: Dp) {
    val img = remember(art) { art?.asImageBitmap() }
    if (img != null) Image(img, null, Modifier.size(s).clip(RoundedCornerShape(r)), contentScale = ContentScale.Crop)
    else Box(Modifier.size(s).clip(RoundedCornerShape(r)).background(Color(0xFF2C2C2E)))
}

@Composable
private fun artColor(art: Bitmap?): Color = remember(art) {
    art?.let {
        runCatching {
            Color(Bitmap.createScaledBitmap(it, 1, 1, true).getPixel(0, 0)).let { c ->
                if (c.red + c.green + c.blue < 0.6f) Color.White else c
            }
        }.getOrNull()
    } ?: IosGreen
}

@Composable
private fun Waveform(color: Color, playing: Boolean) {
    val t = rememberInfiniteTransition(label = "wave")
    val bars = (0 until 5).map { i ->
        t.animateFloat(0.22f, 1f, infiniteRepeatable(tween(340 + i * 85), RepeatMode.Reverse), label = "b$i")
    }
    Canvas(Modifier.size(21.dp, 15.dp)) {
        val bw = size.width / 9f
        bars.forEachIndexed { i, v ->
            val hh = size.height * (if (playing) v.value else 0.2f)
            drawRoundRect(color, Offset(i * bw * 2, (size.height - hh) / 2), Size(bw, hh), CornerRadius(bw / 2))
        }
    }
}
