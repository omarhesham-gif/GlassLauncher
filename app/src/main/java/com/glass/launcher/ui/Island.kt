package com.glass.launcher.ui

import android.content.Context
import android.content.Intent
import android.graphics.BlurMaskFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.glass.launcher.core.Flash
import com.glass.launcher.core.Prefs
import com.glass.launcher.core.SystemState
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

/** Fixed transparent margin around the stationary aura window (never resizes, never intercepts touches). */
const val ISLAND_AURA_PAD_DP = 52f

private val PureCameraGreen = Color(0xFF30D158)
private val PureMicOrange = Color(0xFFFF9500)
private val OpticalDecayEasing = CubicBezierEasing(0.22f, 0.61f, 0.36f, 1f)

/**
 * Hardware-VSync (Choreographer) shared optical light controller:
 * - Zero dependency on Compose MonotonicFrameClock (100% immune to CoroutineContext crashes!).
 * - Keeps the passive untouchable Aura window, the stationary Capsule window, and the Settings
 *   preview in exact frame lockstep at 120Hz without ever resizing or moving any window.
 */
object IslandLight {
    private val mainHandler = Handler(Looper.getMainLooper())
    var level by mutableFloatStateOf(0f)
        private set
    var shimmer by mutableFloatStateOf(0f)
        private set
    var colorArgb by mutableIntStateOf(0xFF25D366.toInt())
        private set
    var activeFlash by mutableStateOf<Flash?>(null)
        private set

    private var lastHandledFlash: Flash? = null
    private var posting = false
    private var startMs = 0L
    private var shimmerDurMs = 0L
    private var clearFlashOnEnd: Flash? = null
    private var segments: Array<Seg> = emptyArray()

    private class Seg(
        val durMs: Long,
        val from: Float,
        val to: Float,
        val ease: (Float) -> Float,
    )

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            posting = false
            val now = SystemClock.uptimeMillis()
            val elapsed = (now - startMs).coerceAtLeast(0L)

            if (shimmerDurMs > 0L) {
                val sf = (elapsed.toFloat() / shimmerDurMs.toFloat()).coerceIn(0f, 1f)
                shimmer = 360f * FastOutSlowInEasing.transform(sf)
            }

            var rem = elapsed
            var finished = true
            var cur = 0f
            for (seg in segments) {
                if (rem < seg.durMs) {
                    val t = (rem.toFloat() / seg.durMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
                    cur = seg.from + (seg.to - seg.from) * seg.ease(t)
                    finished = false
                    break
                }
                rem -= seg.durMs
                cur = seg.to
            }
            level = cur.coerceIn(0f, 1f)

            if (!finished) {
                scheduleNextFrame()
            } else {
                level = 0f
                clearFlashOnEnd?.let { f ->
                    if (activeFlash === f) activeFlash = null
                }
                clearFlashOnEnd = null
            }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private fun scheduleNextFrame() {
        if (!posting) {
            posting = true
            runCatching { Choreographer.getInstance().postFrameCallback(frameCallback) }
                .onFailure { posting = false }
        }
    }

    private fun startTimeline(
        newSegments: Array<Seg>,
        shimmerMs: Long,
        endFlash: Flash? = null,
    ) {
        runOnMain {
            startMs = SystemClock.uptimeMillis()
            segments = newSegments
            shimmerDurMs = shimmerMs
            if (shimmerMs > 0L) shimmer = 0f
            clearFlashOnEnd = endFlash
            scheduleNextFrame()
        }
    }

    fun pulse(argb: Int, durationMs: Int = 1400) {
        if (!Prefs.islandGlow) return
        runOnMain {
            colorArgb = argb
            val cur = level
            startTimeline(
                arrayOf(
                    Seg(150L, cur, 0.88f) { FastOutSlowInEasing.transform(it) },
                    Seg(durationMs.toLong().coerceAtLeast(300L), 0.88f, 0f) { OpticalDecayEasing.transform(it) },
                ),
                shimmerMs = 900L,
                endFlash = clearFlashOnEnd
            )
        }
    }

    fun extinguish() {
        runOnMain {
            activeFlash = null
            lastHandledFlash = null
            SystemState.flash = null
            clearFlashOnEnd = null
            val cur = level
            if (cur <= 0.005f) {
                level = 0f
                return@runOnMain
            }
            startTimeline(
                arrayOf(Seg(220L, cur, 0f) { OpticalDecayEasing.transform(it) }),
                shimmerMs = 0L,
                endFlash = null
            )
        }
    }

    fun onFlashChanged(flash: Flash?, onVibrate: () -> Unit) {
        if (flash == null) {
            lastHandledFlash = null
            if (activeFlash?.kind == Flash.NOTIF) extinguish()
            return
        }
        if (flash === lastHandledFlash) return
        lastHandledFlash = flash

        val allowed = when (flash.kind) {
            Flash.NOTIF -> Prefs.islandNotifs
            Flash.CHARGING, Flash.UNPLUGGED -> Prefs.islandCharging
            Flash.RINGER -> Prefs.islandRinger
            Flash.HEADSET -> Prefs.islandHeadset
            Flash.TORCH, Flash.TIMER_DONE -> true
            else -> false
        }
        if (!allowed || System.currentTimeMillis() - flash.stamp > 4500L) return

        activeFlash = flash
        colorArgb = flash.colorArgb
        onVibrate()

        if (!Prefs.islandGlow) {
            val holdMs = (Prefs.islandDuration * 1000f).toLong().coerceAtLeast(1500L)
            startTimeline(
                arrayOf(Seg(holdMs, 0f, 0f) { it }),
                shimmerMs = 0L,
                endFlash = flash
            )
            return
        }

        val totalMs = when (flash.kind) {
            Flash.TORCH -> 1600L
            Flash.RINGER -> 2600L
            Flash.CHARGING, Flash.UNPLUGGED, Flash.HEADSET -> 3100L
            else -> (Prefs.islandDuration * 1000f).toLong().coerceAtLeast(2200L)
        }
        val decayMs = (totalMs - 760L).coerceAtLeast(900L)
        val startVal = level

        startTimeline(
            arrayOf(
                Seg(260L, startVal, 1f) { FastOutSlowInEasing.transform(it) },
                Seg(250L, 1f, 0.88f) { it },
                Seg(250L, 0.88f, 0.96f) { FastOutSlowInEasing.transform(it) },
                Seg(decayMs, 0.96f, 0f) { OpticalDecayEasing.transform(it) },
            ),
            shimmerMs = 1350L,
            endFlash = flash
        )
    }
}

@Composable
private fun isIslandVisible(): Boolean {
    val rawLight = IslandLight.level
    val isGlowing = rawLight > 0.006f && Prefs.islandGlow
    val camLedOn = Prefs.islandCamLed && SystemState.cameraInUse
    val micLedOn = Prefs.islandMicLed && SystemState.micInUse
    val mediaOn = Prefs.islandMedia && SystemState.media?.playing == true
    // Note: Always allowed on Lock Screen (keyguardLocked)! Only hides in games if user opted in.
    val hideInGame = !SystemState.keyguardLocked && Prefs.islandHideInGames &&
        SystemState.isForegroundGame && !isGlowing && !camLedOn && !micLedOn
    return !hideInGame && (Prefs.islandIdle || isGlowing || camLedOn || micLedOn || mediaOn)
}

/**
 * Passive, untouchable diffused light-bloom layer (`FLAG_NOT_TOUCHABLE`).
 * Fixed size (`pillW + 104dp` x `pillH + 104dp`) so it NEVER resizes, NEVER clips, and NEVER blocks touches.
 */
@Composable
fun IslandAuraOverlay(anchor: Int = IslandAnchor.TOP) {
    val sideAnchored = anchor == IslandAnchor.LEFT || anchor == IslandAnchor.RIGHT
    val pillW = if (sideAnchored) Prefs.islandHeight.dp else Prefs.islandWidth.dp
    val pillH = if (sideAnchored) Prefs.islandWidth.dp else Prefs.islandHeight.dp
    val pad = ISLAND_AURA_PAD_DP.dp

    val visible = isIslandVisible()
    val rawLight = IslandLight.level.coerceIn(0f, 1f)
    val opticalGain = if (visible && Prefs.islandGlow) rawLight.pow(1.55f) * Prefs.islandGlowIntensity else 0f
    val glowColor by animateColorAsState(Color(IslandLight.colorArgb), tween(240), label = "auraHue")
    val spreadDp = Prefs.islandGlowSpread

    Canvas(Modifier.size(pillW + pad * 2, pillH + pad * 2)) {
        if (opticalGain <= 0.004f) return@Canvas
        val left = pad.toPx()
        val top = pad.toPx()
        val pw = pillW.toPx()
        val ph = pillH.toPx()
        val right = left + pw
        val bottom = top + ph
        val r = minOf(pw, ph) / 2f

        val baseBlur = spreadDp.dp.toPx().coerceAtLeast(8f)
        val bloomRatio = 0.90f + 0.10f * rawLight
        val hotCol = lerp(glowColor, Color.White, 0.28f)

        drawIntoCanvas { canvas ->
            val nc = canvas.nativeCanvas
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style = android.graphics.Paint.Style.FILL
            }

            // Layer 1: Wide diffused ambient light cloud
            paint.color = glowColor.copy(alpha = (0.46f * opticalGain).coerceIn(0f, 1f)).toArgb()
            paint.maskFilter = BlurMaskFilter(baseBlur * 1.18f * bloomRatio, BlurMaskFilter.Blur.NORMAL)
            val ex = 3.dp.toPx()
            nc.drawRoundRect(left - ex, top - ex, right + ex, bottom + ex, r + ex, r + ex, paint)

            // Layer 2: Mid-field saturated brand glow
            paint.color = glowColor.copy(alpha = (0.68f * opticalGain).coerceIn(0f, 1f)).toArgb()
            paint.maskFilter = BlurMaskFilter(baseBlur * 0.52f * bloomRatio, BlurMaskFilter.Blur.NORMAL)
            nc.drawRoundRect(left - 1.dp.toPx(), top - 1.dp.toPx(), right + 1.dp.toPx(), bottom + 1.dp.toPx(), r, r, paint)

            // Layer 3: Bright inner corona right along the capsule contour
            paint.color = hotCol.copy(alpha = (0.86f * opticalGain).coerceIn(0f, 1f)).toArgb()
            paint.maskFilter = BlurMaskFilter((baseBlur * 0.19f).coerceAtLeast(2f), BlurMaskFilter.Blur.NORMAL)
            nc.drawRoundRect(left, top, right, bottom, r, r, paint)
        }
    }
}

/**
 * 100% Stationary Dynamic Island Capsule:
 * - Exact fixed dimensions (`pillW` x `pillH`), ZERO scaling, ZERO translation, ZERO window resizing!
 * - All interactions, rim reflections, micro-waveforms, and the single pure solid Green/Orange privacy LED
 *   occur completely in-place while the capsule stays bolted to the physical camera cutout.
 */
@Composable
fun IslandCapsuleOverlay(
    anchor: Int = IslandAnchor.TOP,
    onGlobalAction: (Int) -> Unit = {},
    onOpenSettings: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val sideAnchored = anchor == IslandAnchor.LEFT || anchor == IslandAnchor.RIGHT
    val pillW = if (sideAnchored) Prefs.islandHeight.dp else Prefs.islandWidth.dp
    val pillH = if (sideAnchored) Prefs.islandWidth.dp else Prefs.islandHeight.dp

    val flash = SystemState.flash
    LaunchedEffect(flash) {
        IslandLight.onFlashChanged(flash) { haptic(view) }
    }

    val media = SystemState.media?.takeIf { Prefs.islandMedia }
    val camLedOn = Prefs.islandCamLed && SystemState.cameraInUse
    val micLedOn = Prefs.islandMicLed && SystemState.micInUse

    val showCapsule = isIslandVisible()
    val capsuleAlpha by animateFloatAsState(if (showCapsule) 1f else 0f, tween(200), label = "capAlpha")

    val rawLight = IslandLight.level.coerceIn(0f, 1f)
    val opticalGain = if (Prefs.islandGlow) rawLight.pow(1.55f) * Prefs.islandGlowIntensity else 0f
    val glowColor by animateColorAsState(Color(IslandLight.colorArgb), tween(240), label = "rimHue")
    val sweepDeg = IslandLight.shimmer
    var touchHighlight by remember { mutableStateOf(false) }
    val touchRimAlpha by animateFloatAsState(if (touchHighlight) 0.30f else 0f, tween(140), label = "touchRim")

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            Modifier
                .size(pillW, pillH)
                .alpha(capsuleAlpha)
                .pointerInput(IslandLight.activeFlash, media?.playing, Prefs.islandTapAction) {
                    detectTapGestures(
                        onPress = {
                            // In-place subtle rim gleam only — ZERO scale or position shift!
                            touchHighlight = true
                            tryAwaitRelease()
                            touchHighlight = false
                        },
                        onTap = {
                            haptic(view)
                            val f = IslandLight.activeFlash
                            when {
                                f != null && f.kind == Flash.NOTIF &&
                                    (rawLight > 0.04f || System.currentTimeMillis() - f.stamp < 5000L) -> {
                                    IslandLight.extinguish()
                                    openNotification(ctx, f)
                                }
                                media != null -> {
                                    val tc = media.controller?.transportControls
                                    runCatching { if (media.playing) tc?.pause() else tc?.play() }
                                    IslandLight.pulse(media.accentArgb, 1300)
                                }
                                else -> performIdleTap(ctx, onGlobalAction)
                            }
                        },
                        onLongPress = {
                            haptic(view, true)
                            onOpenSettings()
                        }
                    )
                }
                .pointerInput(IslandLight.activeFlash, media?.playing, Prefs.islandSwipeAction) {
                    var sx = 0f
                    var sy = 0f
                    detectDragGestures(
                        onDragStart = { sx = 0f; sy = 0f },
                        onDragEnd = {
                            val th = 24.dp.toPx()
                            when {
                                sy > th && sy > abs(sx) -> {
                                    haptic(view)
                                    onGlobalAction(NavAction.NOTIFS)
                                }
                                sy < -th && abs(sy) > abs(sx) -> {
                                    if (rawLight > 0.02f) {
                                        haptic(view)
                                        IslandLight.extinguish()
                                    }
                                }
                                abs(sx) > th -> {
                                    haptic(view)
                                    if (IslandLight.activeFlash?.kind == Flash.NOTIF && rawLight > 0.05f) {
                                        IslandLight.extinguish()
                                    } else if (media != null) {
                                        val tc = media.controller?.transportControls
                                        runCatching { if (sx > 0f) tc?.skipToNext() else tc?.skipToPrevious() }
                                        IslandLight.pulse(media.accentArgb, 1200)
                                    } else {
                                        when (Prefs.islandSwipeAction) {
                                            0 -> SystemState.cycleRinger(ctx)
                                            1 -> onGlobalAction(NavAction.QUICK)
                                        }
                                    }
                                }
                            }
                        },
                        onDrag = { ch, d ->
                            ch.consume()
                            sx += d.x; sy += d.y
                        }
                    )
                }
        ) {
            // Pitch-black stationary OLED capsule + in-place optical rim reflection
            Canvas(Modifier.fillMaxSize()) {
                val pw = size.width
                val ph = size.height
                val r = minOf(pw, ph) / 2f

                drawRoundRect(
                    color = Color.Black,
                    topLeft = Offset.Zero,
                    size = Size(pw, ph),
                    cornerRadius = CornerRadius(r, r)
                )

                val rad = Math.toRadians(sweepDeg.toDouble())
                val cx = pw / 2f
                val cy = ph / 2f
                val rimStroke = (if (opticalGain > 0.02f) 1.15.dp else 0.65.dp).toPx()
                val rimBrush = if (opticalGain > 0.02f) {
                    val hi = lerp(glowColor, Color.White, 0.40f).copy(alpha = (0.92f * opticalGain).coerceIn(0.10f, 0.95f))
                    val lo = glowColor.copy(alpha = (0.34f * opticalGain).coerceIn(0.05f, 0.52f))
                    Brush.linearGradient(
                        colors = listOf(hi, lo, hi),
                        start = Offset(cx + (pw * 0.6f * cos(rad)).toFloat(), cy + (ph * 0.6f * sin(rad)).toFloat()),
                        end = Offset(cx - (pw * 0.6f * cos(rad)).toFloat(), cy - (ph * 0.6f * sin(rad)).toFloat())
                    )
                } else {
                    val baseTop = (0.13f + touchRimAlpha).coerceAtMost(0.45f)
                    val baseBot = (0.03f + touchRimAlpha * 0.5f).coerceAtMost(0.25f)
                    Brush.verticalGradient(
                        colors = listOf(Color.White.copy(alpha = baseTop), Color.White.copy(alpha = baseBot)),
                        startY = 0f,
                        endY = ph
                    )
                }
                drawRoundRect(
                    brush = rimBrush,
                    topLeft = Offset(rimStroke / 2f, rimStroke / 2f),
                    size = Size(pw - rimStroke, ph - rimStroke),
                    cornerRadius = CornerRadius(r, r),
                    style = Stroke(width = rimStroke)
                )
            }

            // Stationary inner chambers (micro-glyph on left, single pure solid color LED on right)
            CapsuleChambers(
                vertical = sideAnchored,
                camLedOn = camLedOn,
                micLedOn = micLedOn,
                activeFlash = IslandLight.activeFlash,
                glowVis = rawLight,
                mediaPlaying = media?.playing == true,
                mediaColor = Color(media?.accentArgb ?: 0xFF30D158.toInt()),
            )
        }
    }
}

/**
 * Combined preview/fallback composable (used in Settings preview & Home fallback before Accessibility is enabled).
 * Stacks the stationary passive aura directly behind the stationary capsule.
 */
@Composable
fun DynamicIsland(
    anchor: Int = IslandAnchor.TOP,
    onGlobalAction: (Int) -> Unit = {},
    onOpenSettings: () -> Unit = {},
) {
    Box(contentAlignment = Alignment.Center) {
        IslandAuraOverlay(anchor = anchor)
        IslandCapsuleOverlay(
            anchor = anchor,
            onGlobalAction = onGlobalAction,
            onOpenSettings = onOpenSettings,
        )
    }
}

private fun performIdleTap(ctx: Context, onGlobalAction: (Int) -> Unit) {
    when (Prefs.islandTapAction) {
        0 -> SystemState.toggleTorch(ctx)
        1 -> SystemState.cycleRinger(ctx)
        2 -> { IslandLight.pulse(Prefs.accent, 900); onGlobalAction(NavAction.NOTIFS) }
        3 -> onGlobalAction(NavAction.LOCK)
        else -> IslandLight.pulse(Prefs.accent, 1100)
    }
}

private fun openNotification(ctx: Context, f: Flash) {
    if (f.intent != null && runCatching { f.intent.send() }.isSuccess) return
    if (f.pkg.isNotBlank()) {
        runCatching {
            ctx.packageManager.getLaunchIntentForPackage(f.pkg)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ?.let(ctx::startActivity)
        }
    }
}

/**
 * Splits the stationary black capsule into:
 *  - Chamber 1 (Left / Top): subtle micro app icon during glow OR tiny 4-bar waveform during music
 *  - Center (32dp): completely clear for the physical punch-hole camera lens
 *  - Chamber 2 (Right / Bottom): ONE single pure solid-color privacy dot:
 *      • Pure Green (#30D158) when Camera is in use
 *      • Pure Orange (#FF9500) when Microphone is in use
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
    val ledActive = camLedOn || micLedOn
    // Single pure flat color: pure Green (#30D158) for Camera, pure Orange (#FF9500) for Microphone — never blended!
    var pureLedColor by remember { mutableStateOf(PureCameraGreen) }
    if (camLedOn) pureLedColor = PureCameraGreen
    else if (micLedOn) pureLedColor = PureMicOrange
    val ledAlpha by animateFloatAsState(if (ledActive) 1f else 0f, tween(160), label = "pureLedAlpha")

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
                        modifier = Modifier.size(15.dp).alpha(glowVis.coerceIn(0f, 1f)).clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                }
                mediaPlaying -> {
                    MicroWaveform(mediaColor)
                }
            }
        }
    }

    val rightLed: @Composable () -> Unit = {
        if (ledAlpha > 0.01f) {
            val diameter = Prefs.islandLedSize.dp
            Canvas(Modifier.size(diameter)) {
                drawCircle(
                    color = pureLedColor.copy(alpha = ledAlpha.coerceIn(0f, 1f)),
                    radius = size.minDimension / 2f
                )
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
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { rightLed() }
        }
    } else {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { leftContent() }
            Spacer(Modifier.width(32.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { rightLed() }
        }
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
