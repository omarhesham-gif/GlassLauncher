package com.glass.launcher.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.animation.scaleOut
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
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
private val CameraClearance = 34.dp

/**
 * Ultra-realistic, rock-stable Dynamic Island:
 * - Zero-jitter WindowManager synchronization (synchronous expand + settled shrink).
 * - Hardware camera keep-out clearance in both compact wings and expanded cards.
 * - Authentic iOS Dual Live-Activity detached circle bubble when Music + Timer/Torch run together.
 * - Portrait & Landscape physical camera lock, elastic touch physics, scrubbable seek bar, Control Hub.
 */
@Composable
fun DynamicIsland(
    anchor: Int = IslandAnchor.TOP,
    onWindowBounds: (w: Dp, h: Dp, settled: Boolean) -> Unit = { _, _, _ -> },
    onGlobalAction: (Int) -> Unit = {},
    onOpenSettings: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val cfg = LocalConfiguration.current
    val screenW = cfg.screenWidthDp.dp
    val sideAnchored = anchor == IslandAnchor.LEFT || anchor == IslandAnchor.RIGHT

    var expanded by remember { mutableStateOf(false) }
    var hubTab by remember { mutableIntStateOf(0) } // 0 = media, 1 = controls/timer
    var showTimerChips by remember { mutableStateOf(false) }
    var tucked by remember { mutableStateOf(false) }
    var showFlash by remember { mutableStateOf<Flash?>(null) }
    var pressed by remember { mutableStateOf(false) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var lastTouch by remember { mutableLongStateOf(0L) }

    val flash = SystemState.flash
    val media = SystemState.media?.takeIf { Prefs.islandMedia }
    val timerActive = SystemState.timerTotalSec > 0
    val torchActive = SystemState.torchOn

    // Collapse if device locks or notification shade opens
    LaunchedEffect(SystemState.keyguardLocked, SystemState.shadeOpen) {
        if (SystemState.keyguardLocked || SystemState.shadeOpen) {
            expanded = false
            showTimerChips = false
        }
    }

    LaunchedEffect(media?.title, timerActive, torchActive) { tucked = false }

    LaunchedEffect(flash) {
        if (flash == null) {
            if (showFlash?.kind == Flash.NOTIF) showFlash = null
            return@LaunchedEffect
        }
        val allowed = when (flash.kind) {
            Flash.NOTIF -> Prefs.islandNotifs
            Flash.CHARGING -> Prefs.islandCharging
            Flash.RINGER -> Prefs.islandRinger
            Flash.HEADSET -> Prefs.islandHeadset
            Flash.TIMER_DONE -> true
            else -> false
        }
        if (allowed && System.currentTimeMillis() - flash.stamp < 3000 && !SystemState.keyguardLocked) {
            showFlash = flash
            haptic(view)
            val ms = when (flash.kind) {
                Flash.RINGER -> 2200L
                Flash.CHARGING, Flash.HEADSET -> 2700L
                Flash.TIMER_DONE -> 6000L
                else -> (Prefs.islandDuration * 1000f).toLong()
            }
            delay(ms)
            if (showFlash === flash) showFlash = null
        }
    }

    LaunchedEffect(expanded, lastTouch) {
        if (expanded) {
            delay(10_000L)
            expanded = false
            showTimerChips = false
        }
    }

    val hideOverlay = SystemState.keyguardLocked || SystemState.shadeOpen ||
        (Prefs.islandHideInGames && SystemState.isForegroundGame && !expanded && showFlash == null)

    val mode = when {
        hideOverlay -> Mode.HIDDEN
        expanded -> Mode.EXPANDED
        showFlash?.kind == Flash.NOTIF -> Mode.NOTIF
        showFlash?.kind == Flash.TIMER_DONE -> Mode.TIMER_DONE
        showFlash?.kind == Flash.RINGER -> Mode.RINGER
        showFlash?.kind == Flash.HEADSET -> Mode.HEADSET
        showFlash?.kind == Flash.CHARGING -> Mode.CHARGING
        !tucked && media != null && media.playing -> Mode.MEDIA
        !tucked && timerActive -> Mode.TIMER
        !tucked && torchActive -> Mode.TORCH
        Prefs.islandIdle -> Mode.IDLE
        else -> Mode.HIDDEN
    }

    // Secondary detached bubble when Music is playing AND Timer or Torch is also active (iOS dual Live Activity!)
    val hasSecondaryBubble = !sideAnchored && mode == Mode.MEDIA && (timerActive || torchActive)

    val bw = Prefs.islandWidth.dp
    val bh = Prefs.islandHeight.dp
    val cardW = if (sideAnchored) minOf(screenW - 36.dp, 352.dp) else minOf(screenW - 22.dp, 392.dp)
    val activeTab = if (media != null && hubTab == 0) 0 else 1

    val (tw, th) = when (mode) {
        Mode.HIDDEN -> bh to bh
        Mode.IDLE -> if (sideAnchored) bh to bw else bw to bh
        Mode.MEDIA -> if (sideAnchored) (bh + 4.dp) to (bw + 64.dp) else (bw + 86.dp) to bh
        Mode.TIMER -> if (sideAnchored) (bh + 4.dp) to (bw + 58.dp) else (bw + 84.dp) to bh
        Mode.TORCH -> if (sideAnchored) (bh + 2.dp) to (bw + 44.dp) else (bw + 68.dp) to bh
        Mode.CHARGING -> minOf(cardW, bw + 148.dp) to (bh + 2.dp)
        Mode.RINGER -> minOf(cardW, bw + 136.dp) to (bh + 2.dp)
        Mode.HEADSET -> minOf(cardW, bw + 158.dp) to (bh + 2.dp)
        Mode.TIMER_DONE -> minOf(cardW, bw + 170.dp) to 48.dp
        Mode.NOTIF -> cardW to (if (sideAnchored) 82.dp else 94.dp)
        Mode.EXPANDED -> {
            val baseExpH = if (activeTab == 0) 196.dp else if (showTimerChips || timerActive) 208.dp else 174.dp
            cardW to (if (sideAnchored) baseExpH - 18.dp else baseExpH)
        }
    }

    val bubbleExtraW = if (hasSecondaryBubble) (bh + 8.dp) * 2 else 0.dp
    val totalTargetW = minOf(screenW, tw + bubbleExtraW)
    val totalTargetH = th

    val isExpanding = mode == Mode.EXPANDED || mode == Mode.NOTIF || mode == Mode.TIMER_DONE
    val sizeSpring = if (isExpanding) {
        spring<Dp>(dampingRatio = 0.73f, stiffness = 390f)
    } else {
        spring<Dp>(dampingRatio = 0.80f, stiffness = 460f)
    }
    val w by animateDpAsState(tw, sizeSpring, label = "iw")
    val h by animateDpAsState(th, sizeSpring, label = "ih")
    val a by animateFloatAsState(if (mode == Mode.HIDDEN) 0f else 1f, tween(180), label = "ia")

    val animSettled = abs(w.value - tw.value) < 0.7f && abs(h.value - th.value) < 0.7f

    // Grow overlay window synchronously on composition frame 0 so expanding never clips or jumps
    SideEffect {
        onWindowBounds(totalTargetW, totalTargetH, false)
    }
    // Shrink overlay window only after spring has completely settled
    LaunchedEffect(totalTargetW, totalTargetH, animSettled) {
        if (animSettled) {
            delay(80L)
            onWindowBounds(totalTargetW, totalTargetH, true)
        }
    }

    val pressScale by animateFloatAsState(
        targetValue = when {
            pressed && !expanded -> 1.045f
            pressed && expanded -> 0.988f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.60f, stiffness = 520f),
        label = "ipress"
    )
    val bounceX by animateFloatAsState(dragX * 0.14f, spring(0.65f, 460f), label = "dx")
    val bounceY by animateFloatAsState(dragY * 0.14f, spring(0.65f, 460f), label = "dy")
    val radius = minOf(w / 2, h / 2, 38.dp)
    val rimBrush = remember {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.17f), Color.White.copy(alpha = 0.05f)))
    }

    val naturalDir = LocalLayoutDirection.current
    // Keep outer pill + secondary bubble physically LTR so camera centering is sub-pixel exact
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            // Left invisible balance spacer keeps Main Pill locked dead-center on camera when right bubble is shown
            if (hasSecondaryBubble) {
                Spacer(Modifier.width(bh + 8.dp))
            }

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
                    .shadow(if (isExpanding) 14.dp else 0.dp, RoundedCornerShape(radius), clip = false)
                    .clip(RoundedCornerShape(radius))
                    .background(Color.Black)
                    .border(0.75.dp, rimBrush, RoundedCornerShape(radius))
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
                                        SystemState.flash = null
                                        openFlashTarget(ctx, f)
                                    }
                                    Mode.TIMER_DONE -> {
                                        showFlash = null
                                        SystemState.flash = null
                                    }
                                    Mode.EXPANDED -> Unit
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
                                val thPx = 34.dp.toPx()
                                when {
                                    sumY < -thPx || (anchor == IslandAnchor.LEFT && sumX < -thPx) || (anchor == IslandAnchor.RIGHT && sumX > thPx) -> {
                                        haptic(view)
                                        if (showFlash != null) { showFlash = null; SystemState.flash = null }
                                        else if (expanded) { expanded = false; showTimerChips = false }
                                        else tucked = !tucked
                                    }
                                    !expanded && sumY > thPx -> {
                                        haptic(view)
                                        hubTab = if (media != null) 0 else 1
                                        expanded = true
                                    }
                                    abs(sumX) > thPx -> {
                                        haptic(view)
                                        if (showFlash != null) { showFlash = null; SystemState.flash = null }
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
                                dragX = sumX.coerceIn(-110f, 110f)
                                dragY = sumY.coerceIn(-90f, 90f)
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides naturalDir) {
                    AnimatedContent(
                        targetState = mode,
                        transitionSpec = {
                            (fadeIn(tween(180, 40)) + scaleIn(spring(0.78f, 460f), 0.90f)) togetherWith fadeOut(tween(85))
                        },
                        label = "islandMode"
                    ) { m ->
                        when (m) {
                            Mode.MEDIA -> media?.let { CompactMedia(it, sideAnchored) }
                            Mode.TIMER -> CompactTimer(sideAnchored)
                            Mode.TORCH -> CompactTorch(sideAnchored) { haptic(view); SystemState.toggleTorch(ctx) }
                            Mode.CHARGING -> CompactCharging()
                            Mode.RINGER -> showFlash?.let { CompactRinger(it) }
                            Mode.HEADSET -> showFlash?.let { CompactHeadset(it) }
                            Mode.TIMER_DONE -> CompactTimerDone { showFlash = null; SystemState.flash = null }
                            Mode.NOTIF -> showFlash?.let { NotifContent(it, anchor) }
                            Mode.EXPANDED -> ExpandedHub(
                                anchor = anchor,
                                media = media,
                                activeTab = activeTab,
                                onSwitchTab = { haptic(view); hubTab = it },
                                showTimerChips = showTimerChips,
                                onToggleTimerChips = { haptic(view); showTimerChips = !showTimerChips },
                                onCollapse = { haptic(view); expanded = false; showTimerChips = false },
                                onGlobalAction = { code -> expanded = false; onGlobalAction(code) },
                                onOpenSettings = { expanded = false; onOpenSettings() },
                            )
                            else -> IdleAccentDots(tucked && (media?.playing == true || timerActive || torchActive))
                        }
                    }
                }
            }

            // Detached iOS Secondary Live-Activity Circle Bubble (Timer / Torch while Music plays)
            AnimatedVisibility(
                visible = hasSecondaryBubble,
                enter = fadeIn(tween(180)) + scaleIn(spring(0.68f, 440f), 0.4f),
                exit = fadeOut(tween(120)) + scaleOut(tween(120), 0.4f)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .size(bh)
                            .clip(CircleShape)
                            .background(Color.Black)
                            .border(0.75.dp, rimBrush, CircleShape)
                            .pressable {
                                haptic(view)
                                hubTab = 1
                                expanded = true
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (timerActive) {
                            val frac = (SystemState.timerRemainSec.toFloat() / SystemState.timerTotalSec.coerceAtLeast(1)).coerceIn(0f, 1f)
                            TimerRingGlyph(frac, 18.dp)
                        } else {
                            TorchIcon(BatteryYellow)
                        }
                    }
                }
            }
        }
    }
}

private fun openFlashTarget(ctx: Context, f: Flash?) {
    if (f == null) return
    if (f.intent != null) {
        if (runCatching { f.intent.send() }.isSuccess) return
    }
    if (f.pkg.isNotBlank()) launchPackage(ctx, f.pkg)
}

private fun launchPackage(ctx: Context, pkg: String) {
    if (pkg.isBlank()) return
    runCatching {
        ctx.packageManager.getLaunchIntentForPackage(pkg)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?.let(ctx::startActivity)
    }
}

private fun fmtSec(sec: Int): String = "%d:%02d".format(sec / 60, sec % 60)

@Composable
private fun IdleAccentDots(hasTuckedActivity: Boolean) {
    Box(Modifier.fillMaxSize()) {
        if (hasTuckedActivity) {
            Box(
                Modifier.align(Alignment.CenterEnd).padding(end = 9.dp)
                    .size(6.dp).clip(CircleShape).background(IosAmber)
            )
        }
    }
}

// ------------------------------------------------------------------ Compact Wings (Camera-Safe)
/** Lays out Left Wing + 34dp physical camera keep-out gap + Right Wing. */
@Composable
private fun CompactWings(
    left: @Composable () -> Unit,
    right: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { left() }
            Spacer(Modifier.width(CameraClearance))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { right() }
        }
    }
}

@Composable
private fun CompactMedia(m: MediaInfo, vertical: Boolean) {
    val waveColor = Color(m.accentArgb)
    if (vertical) {
        Column(
            Modifier.fillMaxSize().padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Art(m.art, 23.dp, 7.dp)
            Spacer(Modifier.height(CameraClearance))
            Waveform(waveColor, m.playing)
        }
    } else {
        CompactWings(
            left = { Art(m.art, 23.dp, 7.dp) },
            right = { Waveform(waveColor, m.playing) }
        )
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
            Spacer(Modifier.height(CameraClearance))
            Txt(fmtSec(SystemState.timerRemainSec), 10.5f, IosAmber, FontWeight.Bold, maxLines = 1)
        }
    } else {
        CompactWings(
            left = { TimerRingGlyph(frac, 19.dp) },
            right = { Txt(fmtSec(SystemState.timerRemainSec), 13.5f, IosAmber, FontWeight.SemiBold, maxLines = 1) }
        )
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
            Spacer(Modifier.height(CameraClearance))
            Box(Modifier.size(8.dp).clip(CircleShape).background(BatteryYellow))
        }
    } else {
        CompactWings(
            left = { TorchIcon(BatteryYellow) },
            right = {
                Box(
                    Modifier.clip(CircleShape).background(BatteryYellow.copy(alpha = 0.22f))
                        .pressable(onClick = onToggle).padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Txt(tr("ON", "مضئ"), 10.5f, BatteryYellow, FontWeight.Bold)
                }
            }
        )
    }
}

@Composable
private fun CompactCharging() = CompactWings(
    left = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BoltIcon(IosGreen)
            Spacer(Modifier.width(5.dp))
            Txt(tr("Charging", "يشحن"), 12.5f, Color.White, FontWeight.Medium, maxLines = 1)
        }
    },
    right = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("${SystemState.battery}%", 13.5f, IosGreen, FontWeight.SemiBold, maxLines = 1)
            Spacer(Modifier.width(5.dp))
            BatteryIcon(SystemState.battery, true, Color.White, false)
        }
    }
)

@Composable
private fun CompactRinger(f: Flash) {
    val (badgeCol, isSilent, isFocus) = when (f.extra) {
        0 -> Triple(BatteryRed, true, false)
        1 -> Triple(IosAmber, true, false)
        3 -> Triple(IosIndigo, false, true)
        else -> Triple(IosGreen, false, false)
    }
    CompactWings(
        left = {
            Box(
                Modifier.height(22.dp).clip(CircleShape).background(badgeCol).padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                when {
                    isFocus -> MoonIcon(Color.White)
                    isSilent -> BellSlashIcon(Color.White)
                    else -> BellIcon(Color.White)
                }
            }
        },
        right = {
            Txt(f.title, 13f, if (f.extra == 0) BatteryRed else Color.White, FontWeight.SemiBold, maxLines = 1)
        }
    )
}

@Composable
private fun CompactHeadset(f: Flash) = CompactWings(
    left = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HeadsetIcon(IosGreen)
            Spacer(Modifier.width(6.dp))
            Txt(f.title, 12f, Color.White, FontWeight.SemiBold, maxLines = 1)
        }
    },
    right = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("${SystemState.battery}%", 12f, IosGreen, FontWeight.SemiBold)
            Spacer(Modifier.width(4.dp))
            BatteryIcon(SystemState.battery, false, IosGreen, false)
        }
    }
)

@Composable
private fun CompactTimerDone(onDismiss: () -> Unit) = CompactWings(
    left = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TimerRingGlyph(1f, 20.dp)
            Spacer(Modifier.width(6.dp))
            Txt(tr("Timer", "المؤقت"), 13f, IosAmber, FontWeight.Bold, maxLines = 1)
        }
    },
    right = {
        Box(
            Modifier.clip(CircleShape).background(IosAmber)
                .pressable(onClick = onDismiss).padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            Txt(tr("Done", "انتهى"), 12f, Color.Black, FontWeight.Bold)
        }
    }
)

@Composable
private fun NotifContent(f: Flash, anchor: Int) {
    val icon = remember(f) { runCatching { f.icon?.toBitmap(112, 112)?.asImageBitmap() }.getOrNull() }
    val badge = remember(f) { runCatching { f.appBadge?.toBitmap(56, 56)?.asImageBitmap() }.getOrNull() }
    val topPad = if (anchor == IslandAnchor.TOP) 24.dp else 10.dp
    val startPad = if (anchor == IslandAnchor.LEFT) 28.dp else 14.dp
    val endPad = if (anchor == IslandAnchor.RIGHT) 28.dp else 14.dp

    Row(
        Modifier.fillMaxSize().padding(top = topPad, bottom = 10.dp, start = startPad, end = endPad),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(44.dp)) {
            if (icon != null) {
                Image(
                    icon, null,
                    Modifier.fillMaxSize().clip(if (badge != null) CircleShape else Squircle),
                    contentScale = ContentScale.Crop
                )
            } else {
                Box(Modifier.fillMaxSize().clip(Squircle).background(Accent), Alignment.Center) { BellIcon(Color.White) }
            }
            if (badge != null) {
                Image(
                    badge, null,
                    Modifier.align(Alignment.BottomEnd).offset(2.dp, 2.dp)
                        .size(18.dp).clip(CircleShape).border(1.5.dp, Color.Black, CircleShape)
                )
            }
        }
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

// ------------------------------------------------------------------ Expanded Interactive Hub (Camera-Safe)
@Composable
private fun ExpandedHub(
    anchor: Int,
    media: MediaInfo?,
    activeTab: Int,
    onSwitchTab: (Int) -> Unit,
    showTimerChips: Boolean,
    onToggleTimerChips: () -> Unit,
    onCollapse: () -> Unit,
    onGlobalAction: (Int) -> Unit,
    onOpenSettings: () -> Unit,
) {
    // Keep content clear of the physical punch-hole camera on whichever edge it sits
    val topClear = if (anchor == IslandAnchor.TOP) 28.dp else 12.dp
    val bottomClear = if (anchor == IslandAnchor.BOTTOM) 24.dp else 6.dp
    val leftClear = if (anchor == IslandAnchor.LEFT) 28.dp else 18.dp
    val rightClear = if (anchor == IslandAnchor.RIGHT) 28.dp else 18.dp

    Column(
        Modifier.fillMaxSize().padding(top = topClear, bottom = bottomClear, start = leftClear, end = rightClear)
    ) {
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
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (media != null) {
                repeat(2) { idx ->
                    Box(
                        Modifier.padding(horizontal = 3.dp)
                            .size(if (activeTab == idx) 16.dp else 6.dp, 4.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = if (activeTab == idx) 0.78f else 0.25f))
                            .pressable { onSwitchTab(idx) }
                    )
                }
            } else {
                Box(
                    Modifier.size(34.dp, 4.dp).clip(CircleShape)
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
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Txt(timeText(now), 24f, Color.White, FontWeight.Bold)
                    Spacer(Modifier.width(8.dp))
                    Txt(
                        SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(now)),
                        12f,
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
                Txt("${SystemState.battery}%", 12f, if (SystemState.charging) IosGreen else Color.White, FontWeight.SemiBold)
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

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val torch = SystemState.torchOn
            QuickPill(
                modifier = Modifier.weight(1f),
                active = torch,
                activeColor = BatteryYellow,
                label = tr("Torch", "الكشاف"),
                onClick = { haptic(view); SystemState.toggleTorch(ctx) }
            ) { TorchIcon(if (torch) Color.Black else Color.White) }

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

            QuickPill(
                modifier = Modifier.weight(1f),
                active = false,
                activeColor = Accent,
                label = tr("Lock", "قفل"),
                onClick = { haptic(view); onGlobalAction(NavAction.LOCK) },
                onLongClick = { onGlobalAction(NavAction.QUICK) }
            ) { LockGlyph(Color.White) }
        }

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
                                .pressable { haptic(view); SystemState.startTimer(ctx, mins * 60) },
                            contentAlignment = Alignment.Center
                        ) { Txt(lbl, 12.5f, IosAmber, FontWeight.SemiBold) }
                    }
                }
            }
        }
    }
}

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
        modifier.height(56.dp).clip(RoundedCornerShape(18.dp)).background(bg)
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
            val st = runCatching { m.controller?.playbackState }.getOrNull()
            val dur = runCatching { m.controller?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) }.getOrNull()?.coerceAtLeast(0L) ?: 0L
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
    val durMs = runCatching { m.controller?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) }.getOrNull()?.coerceAtLeast(0L) ?: 0L

    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.pressable { haptic(view); onCollapse(); launchPackage(ctx, m.pkg) }) {
                Art(m.art, 50.dp, 12.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column(
                Modifier.weight(1f).pressable { haptic(view); onCollapse(); launchPackage(ctx, m.pkg) }
            ) {
                Txt(m.title, 15.5f, Color.White, FontWeight.SemiBold, maxLines = 1)
                Txt(m.artist, 13f, Color(0x99FFFFFF), maxLines = 1)
            }
            Spacer(Modifier.width(8.dp))
            Waveform(Color(m.accentArgb), m.playing)
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(28.dp).clip(CircleShape).background(Color(0x22FFFFFF)).pressable(onClick = onSwitchControls),
                contentAlignment = Alignment.Center
            ) { Txt("⊞", 13f, Color.White) }
        }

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
                                runCatching { tc?.seekTo((f * durMs).toLong()) }
                            }
                        }
                    }
                    .pointerInput(durMs) {
                        if (durMs > 0L) {
                            detectHorizontalDragGestures(
                                onDragStart = { o -> scrubbing = true; scrubFrac = (o.x / barW).coerceIn(0f, 1f) },
                                onDragEnd = {
                                    haptic(view)
                                    runCatching { tc?.seekTo((scrubFrac * durMs).toLong()) }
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

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            MediaBtn(0) { haptic(view); runCatching { tc?.skipToPrevious() } }
            MediaBtn(if (m.playing) 1 else 2) { haptic(view); runCatching { if (m.playing) tc?.pause() else tc?.play() } }
            MediaBtn(3) { haptic(view); runCatching { tc?.skipToNext() } }
        }
    }
}

/** 0 previous, 1 pause, 2 play, 3 next – drawn like SF Symbols. */
@Composable
private fun MediaBtn(kind: Int, onClick: () -> Unit) = Box(
    Modifier.size(40.dp).pressable(onClick = onClick), contentAlignment = Alignment.Center
) {
    Canvas(Modifier.size(if (kind == 1 || kind == 2) 24.dp else 28.dp, 20.dp)) {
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
private fun Waveform(color: Color, playing: Boolean) {
    val t = rememberInfiniteTransition(label = "wave")
    val bars = (0 until 5).map { i ->
        t.animateFloat(
            0.22f,
            1f,
            infiniteRepeatable(tween(290 + (i * 73) % 190), RepeatMode.Reverse),
            label = "b$i"
        )
    }
    Canvas(Modifier.size(21.dp, 15.dp)) {
        val bw = size.width / 9f
        val profile = floatArrayOf(0.55f, 0.90f, 1.0f, 0.82f, 0.60f)
        bars.forEachIndexed { i, v ->
            val amp = if (playing) (v.value * profile[i]).coerceIn(0.18f, 1f) else 0.20f
            val hh = size.height * amp
            drawRoundRect(color, Offset(i * bw * 2, (size.height - hh) / 2), Size(bw, hh), CornerRadius(bw / 2))
        }
    }
}
