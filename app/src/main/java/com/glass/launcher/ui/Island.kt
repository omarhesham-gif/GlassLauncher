package com.glass.launcher.ui

import android.content.Context
import android.graphics.BlurMaskFilter
import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.glass.launcher.core.Flash
import com.glass.launcher.core.Prefs
import com.glass.launcher.core.SystemState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

object IslandAnchor {
    const val TOP = 0     // Portrait (ROTATION_0)
    const val LEFT = 1    // Landscape 90° (camera on physical left edge)
    const val RIGHT = 2   // Landscape 270° (camera on physical right edge)
    const val BOTTOM = 3  // Upside-down 180°
}

/** Constant bezel-side padding so the capsule's screen position never shifts by even 1px when glowing. */
val IslandBezelPad = 14.dp

private val LedCameraGreen = Color(0xFF30D158)
private val LedCameraCore = Color(0xFFB8FFD0)
private val LedMicOrange = Color(0xFFFF9500)
private val LedMicCore = Color(0xFFFFE4B5)
private val OpticalDecayEasing = CubicBezierEasing(0.22f, 0.61f, 0.36f, 1f)

/**
 * Refined, Minimalist Optical Dynamic Island:
 * - Never balloons into intrusive screen-blocking banners.
 * - Ignites a diffused, multi-layered Gaussian light aura in the notifying app's brand color
 *   (e.g. Emerald Green for WhatsApp) that naturally decays like a physical light source.
 * - Houses a realistic hardware-style indicator lamp inside the capsule:
 *     • Emerald Green LED when the Camera is in use
 *     • Warm Orange LED when the Microphone is in use
 * - Interactive right in place: tap while glowing opens the notification; tap/swipe controls music
 *   or triggers quick actions (Torch, Silent/Ring, Notifications) with tactile light feedback.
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
    val scope = rememberCoroutineScope()
    val sideAnchored = anchor == IslandAnchor.LEFT || anchor == IslandAnchor.RIGHT

    val pillW = if (sideAnchored) Prefs.islandHeight.dp else Prefs.islandWidth.dp
    val pillH = if (sideAnchored) Prefs.islandWidth.dp else Prefs.islandHeight.dp

    val flash = SystemState.flash
    val media = SystemState.media?.takeIf { Prefs.islandMedia }
    val camLedOn = Prefs.islandCamLed && SystemState.cameraInUse
    val micLedOn = Prefs.islandMicLed && SystemState.micInUse

    var activeFlash by remember { mutableStateOf<Flash?>(null) }
    var targetGlowArgb by remember { mutableIntStateOf(0xFF25D366.toInt()) }
    val lightAnim = remember { Animatable(0f) }
    val shimmerAngle = remember { Animatable(0f) }

    var pressed by remember { mutableStateOf(false) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }

    fun triggerLocalPulse(colorArgb: Int, durationMs: Int = 1500) {
        if (!Prefs.islandGlow) return
        targetGlowArgb = colorArgb
        scope.launch {
            lightAnim.animateTo(0.85f, tween(160, easing = FastOutSlowInEasing))
            lightAnim.animateTo(0f, tween(durationMs, easing = OpticalDecayEasing))
        }
        scope.launch {
            shimmerAngle.snapTo(0f)
            shimmerAngle.animateTo(360f, tween(900, easing = FastOutSlowInEasing))
        }
    }

    // Physical light ignition -> gentle breath -> natural optical decay
    LaunchedEffect(flash) {
        if (flash == null) {
            if (activeFlash?.kind == Flash.NOTIF) {
                activeFlash = null
                lightAnim.animateTo(0f, tween(320, easing = OpticalDecayEasing))
            }
            return@LaunchedEffect
        }
        val allowed = when (flash.kind) {
            Flash.NOTIF -> Prefs.islandNotifs
            Flash.CHARGING, Flash.UNPLUGGED -> Prefs.islandCharging
            Flash.RINGER -> Prefs.islandRinger
            Flash.HEADSET -> Prefs.islandHeadset
            Flash.TORCH, Flash.TIMER_DONE -> true
            else -> false
        }
        if (!allowed || System.currentTimeMillis() - flash.stamp > 3500L || SystemState.keyguardLocked) {
            return@LaunchedEffect
        }
        activeFlash = flash
        targetGlowArgb = flash.colorArgb
        haptic(view)

        if (!Prefs.islandGlow) {
            delay((Prefs.islandDuration * 1000f).toLong())
            if (activeFlash === flash) activeFlash = null
            return@LaunchedEffect
        }

        val totalMs = when (flash.kind) {
            Flash.TORCH -> 1600L
            Flash.RINGER -> 2600L
            Flash.CHARGING, Flash.UNPLUGGED, Flash.HEADSET -> 3100L
            else -> (Prefs.islandDuration * 1000f).toLong().coerceAtLeast(2200L)
        }

        launch {
            shimmerAngle.snapTo(0f)
            shimmerAngle.animateTo(360f, tween(1350, easing = FastOutSlowInEasing))
        }

        // 1. Soft optical ignition (lamp turning on)
        lightAnim.animateTo(1f, tween(270, easing = FastOutSlowInEasing))
        // 2. Subtle living filament breath
        lightAnim.animateTo(0.86f, tween(260, easing = LinearEasing))
        lightAnim.animateTo(0.96f, tween(260, easing = FastOutSlowInEasing))
        // 3. Long smooth natural decay to darkness
        val decayMs = (totalMs - 790L).toInt().coerceAtLeast(900)
        lightAnim.animateTo(0f, tween(decayMs, easing = OpticalDecayEasing))
        if (activeFlash === flash) activeFlash = null
    }

    // Perceptual gamma curve makes the fading tail look like a real dimming light source
    val rawLight = lightAnim.value.coerceIn(0f, 1f)
    val opticalGain = rawLight.pow(1.55f) * Prefs.islandGlowIntensity
    val glowColor by animateColorAsState(Color(targetGlowArgb), tween(240), label = "glowHue")
    val isGlowing = opticalGain > 0.006f

    val hideAll = SystemState.keyguardLocked || SystemState.shadeOpen ||
        (Prefs.islandHideInGames && SystemState.isForegroundGame && !isGlowing && !camLedOn && !micLedOn)
    val showCapsule = !hideAll && (Prefs.islandIdle || isGlowing || camLedOn || micLedOn || media?.playing == true)
    val capsuleAlpha by animateFloatAsState(if (showCapsule) 1f else 0f, tween(220), label = "capAlpha")

    // Window canvas padding: expands generously while glowing so Gaussian blur NEVER clips at window edges,
    // and shrinks tightly around the pill once light finishes fading so surrounding status bar stays touch-free.
    val spreadDp = (Prefs.islandGlowSpread + 16f).dp
    val sidePad = if (isGlowing) spreadDp else 4.dp
    val inwardPad = if (isGlowing) spreadDp else 4.dp

    val winW = if (sideAnchored) (IslandBezelPad + pillW + inwardPad) else (pillW + sidePad * 2)
    val winH = if (sideAnchored) (pillH + sidePad * 2) else (IslandBezelPad + pillH + inwardPad)

    SideEffect {
        onWindowBounds(winW, winH, !isGlowing)
    }
    LaunchedEffect(isGlowing, winW, winH) {
        if (!isGlowing) {
            delay(80L)
            onWindowBounds(winW, winH, true)
        }
    }

    // Subtle tactile micro-response (never enlarges intrusively!)
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else if (rawLight > 0.82f) 1.022f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 500f),
        label = "pillScale"
    )
    val nudgeX by animateFloatAsState(dragX * 0.10f, spring(0.7f, 480f), label = "nx")
    val nudgeY by animateFloatAsState(dragY * 0.10f, spring(0.7f, 480f), label = "ny")

    val padTop = if (anchor == IslandAnchor.TOP) IslandBezelPad else if (anchor == IslandAnchor.BOTTOM) inwardPad else sidePad
    val padBottom = if (anchor == IslandAnchor.BOTTOM) IslandBezelPad else if (anchor == IslandAnchor.TOP) inwardPad else sidePad
    val padLeft = if (anchor == IslandAnchor.LEFT) IslandBezelPad else if (anchor == IslandAnchor.RIGHT) inwardPad else sidePad
    val padRight = if (anchor == IslandAnchor.RIGHT) IslandBezelPad else if (anchor == IslandAnchor.LEFT) inwardPad else sidePad

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            Modifier
                .size(winW, winH)
                .alpha(capsuleAlpha)
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                    translationX = nudgeX
                    translationY = nudgeY
                }
        ) {
            // 1. Hardware-Accelerated Multi-Layer Gaussian Optical Light Source + Pitch-Black OLED Capsule
            val spreadPxGain = Prefs.islandGlowSpread
            val sweepDeg = shimmerAngle.value
            Canvas(Modifier.fillMaxSize()) {
                val left = padLeft.toPx()
                val top = padTop.toPx()
                val pw = pillW.toPx()
                val ph = pillH.toPx()
                val right = left + pw
                val bottom = top + ph
                val r = minOf(pw, ph) / 2f

                if (opticalGain > 0.005f) {
                    val baseBlur = spreadPxGain.dp.toPx().coerceAtLeast(8f)
                    val bloomRatio = 0.88f + 0.12f * rawLight
                    val outerCol = glowColor
                    val hotCol = lerp(glowColor, Color.White, 0.32f)

                    drawIntoCanvas { canvas ->
                        val nc = canvas.nativeCanvas
                        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                            style = android.graphics.Paint.Style.FILL
                        }

                        // Layer A: Wide atmospheric diffused light cloud
                        paint.color = outerCol.copy(alpha = (0.45f * opticalGain).coerceIn(0f, 1f)).toArgb()
                        paint.maskFilter = BlurMaskFilter(baseBlur * 1.18f * bloomRatio, BlurMaskFilter.Blur.NORMAL)
                        val ex = 3.dp.toPx()
                        nc.drawRoundRect(left - ex, top - ex * 0.5f, right + ex, bottom + ex, r + ex, r + ex, paint)

                        // Layer B: Mid-field saturated brand glow
                        paint.color = outerCol.copy(alpha = (0.68f * opticalGain).coerceIn(0f, 1f)).toArgb()
                        paint.maskFilter = BlurMaskFilter(baseBlur * 0.52f * bloomRatio, BlurMaskFilter.Blur.NORMAL)
                        nc.drawRoundRect(left - 1.dp.toPx(), top, right + 1.dp.toPx(), bottom + 1.5.dp.toPx(), r, r, paint)

                        // Layer C: Luminous inner corona hugging the capsule edge
                        paint.color = hotCol.copy(alpha = (0.85f * opticalGain).coerceIn(0f, 1f)).toArgb()
                        paint.maskFilter = BlurMaskFilter((baseBlur * 0.19f).coerceAtLeast(2f), BlurMaskFilter.Blur.NORMAL)
                        nc.drawRoundRect(left, top, right, bottom, r, r, paint)
                    }
                }

                // Layer D: Pure pitch-black OLED capsule body (blocks inner bleed so camera & LEDs stay razor-sharp)
                drawRoundRect(
                    color = Color.Black,
                    topLeft = Offset(left, top),
                    size = Size(pw, ph),
                    cornerRadius = CornerRadius(r, r)
                )

                // Layer E: Subtle smoked-glass rim at rest, or luminous colored specular rim when glowing
                val rad = Math.toRadians(sweepDeg.toDouble())
                val cx = left + pw / 2f
                val cy = top + ph / 2f
                val rimStroke = (if (opticalGain > 0.02f) 1.15.dp else 0.65.dp).toPx()
                val rimBrush = if (opticalGain > 0.02f) {
                    val hi = lerp(glowColor, Color.White, 0.45f).copy(alpha = (0.92f * opticalGain).coerceIn(0.08f, 0.95f))
                    val lo = glowColor.copy(alpha = (0.32f * opticalGain).coerceIn(0.04f, 0.5f))
                    androidx.compose.ui.graphics.Brush.linearGradient(
                        colors = listOf(hi, lo, hi),
                        start = Offset(cx + (pw * 0.6f * cos(rad)).toFloat(), cy + (ph * 0.6f * sin(rad)).toFloat()),
                        end = Offset(cx - (pw * 0.6f * cos(rad)).toFloat(), cy - (ph * 0.6f * sin(rad)).toFloat())
                    )
                } else {
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        colors = listOf(Color.White.copy(alpha = 0.13f), Color.White.copy(alpha = 0.03f)),
                        startY = top,
                        endY = bottom
                    )
                }
                drawRoundRect(
                    brush = rimBrush,
                    topLeft = Offset(left + rimStroke / 2f, top + rimStroke / 2f),
                    size = Size(pw - rimStroke, ph - rimStroke),
                    cornerRadius = CornerRadius(r, r),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = rimStroke)
                )
            }

            // 2. Interactive Sleek Capsule Interior (Touch Gestures + Hardware Privacy LEDs + Subtle Micro-Glyph)
            Box(
                Modifier
                    .padding(start = padLeft, top = padTop, end = padRight, bottom = padBottom)
                    .size(pillW, pillH)
                    .pointerInput(activeFlash, media?.playing, Prefs.islandTapAction) {
                        detectTapGestures(
                            onPress = {
                                pressed = true
                                tryAwaitRelease()
                                pressed = false
                            },
                            onTap = {
                                haptic(view)
                                val f = activeFlash
                                when {
                                    // 1. Tap while notification glow is active -> opens notification directly!
                                    f != null && f.kind == Flash.NOTIF && (rawLight > 0.04f || System.currentTimeMillis() - f.stamp < 5000L) -> {
                                        activeFlash = null
                                        SystemState.flash = null
                                        scope.launch { lightAnim.animateTo(0f, tween(200)) }
                                        openNotification(ctx, f)
                                    }
                                    // 2. Tap while music is active -> Play/Pause in place with album-colored glow!
                                    media != null -> {
                                        val tc = media.controller?.transportControls
                                        runCatching { if (media.playing) tc?.pause() else tc?.play() }
                                        triggerLocalPulse(media.accentArgb, 1300)
                                    }
                                    // 3. Idle sleek quick action
                                    else -> performIdleTap(ctx, onGlobalAction, ::triggerLocalPulse)
                                }
                            },
                            onLongPress = {
                                haptic(view, true)
                                onOpenSettings()
                            }
                        )
                    }
                    .pointerInput(activeFlash, media?.playing, Prefs.islandSwipeAction) {
                        var sx = 0f
                        var sy = 0f
                        detectDragGestures(
                            onDragStart = { sx = 0f; sy = 0f },
                            onDragEnd = {
                                val th = 26.dp.toPx()
                                when {
                                    // Swipe down -> pull down Notification Center
                                    sy > th && sy > abs(sx) -> {
                                        haptic(view)
                                        onGlobalAction(NavAction.NOTIFS)
                                    }
                                    // Swipe up -> dismiss active glow
                                    sy < -th && abs(sy) > abs(sx) -> {
                                        if (rawLight > 0.02f) {
                                            haptic(view)
                                            activeFlash = null
                                            SystemState.flash = null
                                            scope.launch { lightAnim.animateTo(0f, tween(220)) }
                                        }
                                    }
                                    // Horizontal swipe -> dismiss glow, skip music track, or idle swipe action
                                    abs(sx) > th -> {
                                        haptic(view)
                                        if (activeFlash?.kind == Flash.NOTIF && rawLight > 0.05f) {
                                            activeFlash = null
                                            SystemState.flash = null
                                            scope.launch { lightAnim.animateTo(0f, tween(220)) }
                                        } else if (media != null) {
                                            val tc = media.controller?.transportControls
                                            runCatching { if (sx > 0f) tc?.skipToNext() else tc?.skipToPrevious() }
                                            triggerLocalPulse(media.accentArgb, 1200)
                                        } else {
                                            when (Prefs.islandSwipeAction) {
                                                0 -> SystemState.cycleRinger(ctx)
                                                1 -> onGlobalAction(NavAction.QUICK)
                                            }
                                        }
                                    }
                                }
                                dragX = 0f; dragY = 0f
                            },
                            onDragCancel = { dragX = 0f; dragY = 0f },
                            onDrag = { ch, d ->
                                ch.consume()
                                sx += d.x; sy += d.y
                                dragX = sx.coerceIn(-80f, 80f)
                                dragY = sy.coerceIn(-60f, 60f)
                            }
                        )
                    }
            ) {
                CapsuleChambers(
                    vertical = sideAnchored,
                    camLedOn = camLedOn,
                    micLedOn = micLedOn,
                    activeFlash = activeFlash,
                    glowVis = rawLight,
                    mediaPlaying = media?.playing == true,
                    mediaColor = Color(media?.accentArgb ?: 0xFF30D158.toInt()),
                )
            }
        }
    }
}

private fun performIdleTap(
    ctx: Context,
    onGlobalAction: (Int) -> Unit,
    pulse: (Int, Int) -> Unit,
) {
    when (Prefs.islandTapAction) {
        0 -> SystemState.toggleTorch(ctx)
        1 -> SystemState.cycleRinger(ctx)
        2 -> { pulse(Prefs.accent, 900); onGlobalAction(NavAction.NOTIFS) }
        3 -> onGlobalAction(NavAction.LOCK)
        else -> pulse(Prefs.accent, 1100)
    }
}

private fun openNotification(ctx: Context, f: Flash) {
    if (f.intent != null && runCatching { f.intent.send() }.isSuccess) return
    if (f.pkg.isNotBlank()) {
        runCatching {
            ctx.packageManager.getLaunchIntentForPackage(f.pkg)
                ?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                ?.let(ctx::startActivity)
        }
    }
}

/**
 * Splits the sleek black capsule into:
 *  - Chamber 1 (Left / Top): ultra-subtle micro app badge during glow OR tiny 4-bar waveform during music
 *  - Center (32dp): completely clear for the physical punch-hole camera lens
 *  - Chamber 2 (Right / Bottom): realistic hardware-style Green Camera LED & Orange Microphone LED
 */
@Composable
private fun CapsuleChambers(
    vertical: Boolean,
    camLedOn: Boolean,
    micLedOn: Boolean,
    activeFlash: Flash?,
    glowVis: Float,
    mediaPlaying: Boolean,
    mediaColor: Color,
) {
    val camAlpha by animateFloatAsState(if (camLedOn) 1f else 0f, tween(280), label = "camLed")
    val micAlpha by animateFloatAsState(if (micLedOn) 1f else 0f, tween(280), label = "micLed")

    // Gentle living hardware LED breath (0.88 .. 1.0)
    val inf = rememberInfiniteTransition(label = "ledBreath")
    val ledPulse by inf.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(1800, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "lp"
    )

    val notifGlyph = remember(activeFlash) {
        if (activeFlash?.kind == Flash.NOTIF) {
            runCatching { (activeFlash.appBadge ?: activeFlash.icon)?.toBitmap(48, 48)?.asImageBitmap() }.getOrNull()
        } else null
    }

    val leftContent: @Composable () -> Unit = {
        if (Prefs.islandMicroGlyph) {
            when {
                notifGlyph != null && glowVis > 0.08f -> {
                    Image(
                        notifGlyph,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp).alpha(glowVis.coerceIn(0f, 1f)).clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                }
                mediaPlaying -> {
                    MicroWaveform(mediaColor)
                }
            }
        }
    }

    val rightLeds: @Composable () -> Unit = {
        if (camAlpha > 0.01f || micAlpha > 0.01f) {
            val ledDp = Prefs.islandLedSize.dp
            if (vertical) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (camAlpha > 0.01f) {
                        PrivacyLedLamp(LedCameraGreen, LedCameraCore, ledDp, camAlpha * ledPulse)
                    }
                    if (micAlpha > 0.01f) {
                        val s = if (camAlpha > 0.01f) (ledDp * 0.82f).coerceAtLeast(4.dp) else ledDp
                        PrivacyLedLamp(LedMicOrange, LedMicCore, s, micAlpha * ledPulse)
                    }
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (camAlpha > 0.01f) {
                        PrivacyLedLamp(LedCameraGreen, LedCameraCore, ledDp, camAlpha * ledPulse)
                    }
                    if (micAlpha > 0.01f) {
                        val s = if (camAlpha > 0.01f) (ledDp * 0.82f).coerceAtLeast(4.dp) else ledDp
                        PrivacyLedLamp(LedMicOrange, LedMicCore, s, micAlpha * ledPulse)
                    }
                }
            }
        }
    }

    if (vertical) {
        Column(
            Modifier.fillMaxSize().padding(vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { leftContent() }
            Spacer(Modifier.height(32.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { rightLeds() }
        }
    } else {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { leftContent() }
            Spacer(Modifier.width(32.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { rightLeds() }
        }
    }
}

/** Realistic physical jewel indicator LED with soft inner Gaussian halo + saturated body + specular lens core. */
@Composable
fun PrivacyLedLamp(
    color: Color,
    coreColor: Color,
    diameter: Dp,
    alpha: Float,
) {
    val boxSize = diameter + 8.dp
    Canvas(Modifier.size(boxSize)) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val rad = diameter.toPx() / 2f
        val a = alpha.coerceIn(0f, 1f)

        // 1. Soft inner optical glow pool inside the dark glass capsule
        drawIntoCanvas { canvas ->
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color.copy(alpha = (0.62f * a).coerceIn(0f, 1f)).toArgb()
                maskFilter = BlurMaskFilter((rad * 1.5f).coerceAtLeast(2f), BlurMaskFilter.Blur.NORMAL)
            }
            canvas.nativeCanvas.drawCircle(cx, cy, rad * 1.25f, paint)
        }

        // 2. Crisp saturated LED emitter body
        drawCircle(
            color = color.copy(alpha = a),
            radius = rad,
            center = Offset(cx, cy)
        )

        // 3. Subtle specular jewel core reflection
        drawCircle(
            color = coreColor.copy(alpha = (0.85f * a).coerceIn(0f, 1f)),
            radius = rad * 0.36f,
            center = Offset(cx - rad * 0.20f, cy - rad * 0.20f)
        )
    }
}

@Composable
private fun MicroWaveform(color: Color) {
    val t = rememberInfiniteTransition(label = "mwave")
    val bars = (0 until 4).map { i ->
        t.animateFloat(
            0.25f,
            1f,
            infiniteRepeatable(tween(310 + (i * 83) % 180), RepeatMode.Reverse),
            label = "mb$i"
        )
    }
    Canvas(Modifier.size(14.dp, 11.dp)) {
        val bw = size.width / 7f
        val profile = floatArrayOf(0.62f, 1.0f, 0.85f, 0.58f)
        bars.forEachIndexed { i, v ->
            val hh = size.height * (v.value * profile[i]).coerceIn(0.22f, 1f)
            drawRoundRect(
                color = color,
                topLeft = Offset(i * bw * 2f, (size.height - hh) / 2f),
                size = Size(bw, hh),
                cornerRadius = CornerRadius(bw / 2f, bw / 2f)
            )
        }
    }
}
