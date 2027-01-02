package com.glass.launcher.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glass.launcher.core.Prefs
import com.glass.launcher.core.Wallpaper
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

// ------------------------------------------------------------------ theme
@Composable
fun isDark(): Boolean = when (Prefs.themeMode) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }

val Accent: Color get() = Color(Prefs.accent)
val IosGreen = Color(0xFF34C759)

@Composable fun textColor() = if (isDark()) Color.White else Color(0xFF111114)
@Composable fun subTextColor() = if (isDark()) Color(0x99EBEBF5) else Color(0x993C3C43)

// ------------------------------------------------------------------ shapes
/** Apple-like continuous corner (superellipse, n = 5). */
val Squircle: Shape = GenericShape { size, _ ->
    val n = 5.0; val w = size.width / 2f; val h = size.height / 2f
    for (i in 0..96) {
        val t = i / 96.0 * 2 * Math.PI
        val c = cos(t); val s = sin(t)
        val x = w + w * (abs(c).pow(2 / n) * sign(c)).toFloat()
        val y = h + h * (abs(s).pow(2 / n) * sign(s)).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

fun iconShape(i: Int = Prefs.iconShape): Shape = when (i) {
    1 -> CircleShape
    2 -> RoundedCornerShape(26)
    3 -> RoundedCornerShape(50, 50, 50, 14)
    4 -> RoundedCornerShape(12)
    else -> Squircle
}

// ------------------------------------------------------------------ Liquid Glass
/**
 * Liquid Glass surface: samples the pre-blurred wallpaper exactly behind itself,
 * adds a tint, a soft top glow and a specular rim that catches the "light".
 */
@Composable
fun Glass(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(28.dp),
    dark: Boolean = isDark(),
    tint: Float = Prefs.glassTint,
    elevation: Float = 10f,
    content: @Composable BoxScope.() -> Unit = {},
) {
    // State is ONLY read inside drawBehind -> skips Composition & Layout phases completely on scroll/pager!
    val posState = remember { mutableStateOf(Offset.Zero) }
    val blurred = Wallpaper.blurred
    val view = LocalView.current
    val cfg = LocalConfiguration.current
    val density = LocalDensity.current
    val fallbackW = with(density) { cfg.screenWidthDp.dp.toPx() }.coerceAtLeast(1f)
    val fallbackH = with(density) { cfg.screenHeightDp.dp.toPx() }.coerceAtLeast(1f)
    val hl = Prefs.glassHighlight
    Box(
        modifier
            .shadow(elevation.dp, shape, clip = false, ambientColor = Color(0x33000000), spotColor = Color(0x44000000))
            .onGloballyPositioned { coords ->
                val p = coords.positionInRoot()
                val cur = posState.value
                if (abs(p.x - cur.x) >= 2.5f || abs(p.y - cur.y) >= 2.5f) {
                    posState.value = p
                }
            }
            .clip(shape)
            .drawBehind {
                val pos = posState.value
                if (blurred != null && pos.x.isFinite() && pos.y.isFinite() &&
                    size.width > 1f && size.height > 1f && size.width.isFinite() && size.height.isFinite()
                ) {
                    val rw = (view.rootView.width.takeIf { it > 0 }?.toFloat() ?: fallbackW).coerceAtLeast(1f)
                    val rh = (view.rootView.height.takeIf { it > 0 }?.toFloat() ?: fallbackH).coerceAtLeast(1f)
                    val kx = blurred.width / rw
                    val ky = blurred.height / rh
                    val sx = (pos.x * kx).roundToInt().coerceIn(0, blurred.width - 1)
                    val sy = (pos.y * ky).roundToInt().coerceIn(0, blurred.height - 1)
                    val sw = (size.width * kx).roundToInt().coerceIn(1, blurred.width - sx)
                    val sh = (size.height * ky).roundToInt().coerceIn(1, blurred.height - sy)
                    drawImage(
                        blurred,
                        IntOffset(sx, sy),
                        IntSize(sw, sh),
                        dstSize = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1)),
                        filterQuality = FilterQuality.Low
                    )
                } else drawRect(if (dark) Color(0xFF1C1C1E) else Color(0xFFE5E5EA))
                drawRect(if (dark) Color.Black.copy(alpha = tint + 0.06f) else Color.White.copy(alpha = tint + 0.1f))
                // inner top glow (light refraction)
                drawRect(Brush.verticalGradient(0f to Color.White.copy(alpha = 0.16f * hl), 0.45f to Color.Transparent))
            }
            .drawWithContent {
                drawContent()
                val outline = shape.createOutline(size, layoutDirection, this)
                drawOutline(
                    outline,
                    Brush.linearGradient(
                        0f to Color.White.copy(alpha = 0.52f * hl),
                        0.32f to Color.White.copy(alpha = 0.10f * hl),
                        0.72f to Color.White.copy(alpha = 0.05f * hl),
                        1f to Color.White.copy(alpha = 0.32f * hl),
                        start = Offset.Zero, end = Offset(size.width, size.height)
                    ),
                    style = Stroke(width = 0.9.dp.toPx())
                )
            },
        content = content
    )
}

/** Liquid "squish" on press – the element scales with a springy feel like iOS. */
fun Modifier.pressable(onLongClick: (() -> Unit)? = null, onClick: () -> Unit): Modifier = composed {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (pressed) 0.91f else 1f,
        spring(dampingRatio = 0.62f, stiffness = 520f),
        label = "press"
    )
    val view = LocalView.current
    val tap by rememberUpdatedState(onClick)
    val long by rememberUpdatedState(onLongClick)
    this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .pointerInput(onLongClick != null) {
            detectTapGestures(
                onPress = { pressed = true; tryAwaitRelease(); pressed = false },
                onTap = { tap() },
                onLongPress = if (onLongClick != null) { _ -> haptic(view, true); long?.invoke() } else null
            )
        }
}

fun haptic(view: android.view.View, strong: Boolean = false) {
    if (Prefs.haptics) view.performHapticFeedback(
        if (strong) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.CLOCK_TICK
    )
}

// ------------------------------------------------------------------ iOS controls
@Composable
fun IosSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    val view = LocalView.current
    val x by animateDpAsState(if (checked) 22.dp else 2.dp, spring(0.7f, Spring.StiffnessMedium), label = "sw")
    val track by animateColorAsState(if (checked) IosGreen else if (isDark()) Color(0xFF39393D) else Color(0xFFE9E9EA), label = "tr")
    Box(
        Modifier.size(51.dp, 31.dp).clip(CircleShape).background(track)
            .clickable(remember { MutableInteractionSource() }, null) { haptic(view); onChange(!checked) }
    ) {
        Box(Modifier.offset(x = x, y = 2.dp).size(27.dp).shadow(3.dp, CircleShape).background(Color.White, CircleShape))
    }
}

@Composable
fun IosSlider(value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit, modifier: Modifier = Modifier) {
    var width by remember { mutableStateOf(1f) }
    val span = (range.endInclusive - range.start).takeIf { it.isFinite() && it > 0f } ?: 1f
    val safeVal = if (value.isFinite()) value else range.start
    val frac = ((safeVal - range.start) / span).coerceIn(0f, 1f)
    val dark = isDark()
    val emit by rememberUpdatedState(onChange)
    fun set(px: Float) {
        if (!px.isFinite() || width <= 0f) return
        emit(range.start + (px / width).coerceIn(0f, 1f) * span)
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            modifier.fillMaxWidth().height(32.dp)
                .onGloballyPositioned { width = it.size.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(range) { detectTapGestures { set(it.x) } }
                .pointerInput(range) { detectHorizontalDragGestures { ch, _ -> ch.consume(); set(ch.position.x) } },
            contentAlignment = Alignment.CenterStart
        ) {
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(if (dark) Color(0xFF3A3A3C) else Color(0xFFD1D1D6)))
            Box(Modifier.fillMaxWidth(frac).height(4.dp).clip(CircleShape).background(Accent))
            val d = LocalDensity.current
            Box(
                Modifier.offset(x = with(d) { (frac * (width - 28.dp.toPx()).coerceAtLeast(0f)).toDp() })
                    .size(28.dp).shadow(4.dp, CircleShape).background(Color.White, CircleShape)
            )
        }
    }
}

@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val dark = isDark()
    val view = LocalView.current
    Row(
        modifier.fillMaxWidth().height(32.dp).clip(RoundedCornerShape(9.dp))
            .background(if (dark) Color(0xFF2C2C2E) else Color(0xFFEEEEF0)).padding(2.dp)
    ) {
        options.forEachIndexed { i, s ->
            val sel = i == selected
            Box(
                Modifier.weight(1f).fillMaxHeight()
                    .then(if (sel) Modifier.shadow(2.dp, RoundedCornerShape(7.dp)).background(if (dark) Color(0xFF636366) else Color.White, RoundedCornerShape(7.dp)) else Modifier)
                    .clickable(remember { MutableInteractionSource() }, null) { haptic(view); onSelect(i) },
                contentAlignment = Alignment.Center
            ) {
                BasicText(s, style = TextStyle(color = textColor(), fontSize = 13.sp, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal), maxLines = 1)
            }
        }
    }
}

@Composable
fun Txt(s: String, size: Float = 16f, color: Color = textColor(), weight: FontWeight = FontWeight.Normal, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) =
    BasicText(s, modifier, style = TextStyle(color = color, fontSize = size.sp, fontWeight = weight), maxLines = maxLines)

fun Size.minDim() = minOf(width, height)

@Suppress("unused")
@Composable
fun Spacer(w: Int = 0, h: Int = 0) = Box(Modifier.width(w.dp).height(h.dp))
