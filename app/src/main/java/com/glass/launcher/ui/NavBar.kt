package com.glass.launcher.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.glass.launcher.core.Prefs
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sign

object NavAction {
    const val HOME = 1; const val BACK = 2; const val RECENTS = 3; const val PREV_APP = 4
    const val LOCK = 5; const val NOTIFS = 6; const val QUICK = 7; const val POWER = 8

    fun doubleTap(i: Int = Prefs.navDoubleTap) = when (i) { 1 -> LOCK; 2 -> NOTIFS; 3 -> QUICK; else -> 0 }
    fun longPress(i: Int = Prefs.navLongPress) = when (i) { 1 -> RECENTS; 2 -> NOTIFS; 3 -> POWER; else -> 0 }
    fun side(i: Int = Prefs.navSideSwipe) = when (i) { 0 -> BACK; 1 -> PREV_APP; else -> 0 }
}

private fun rubberBand(delta: Float, limit: Float): Float =
    if (limit <= 0f) 0f else limit * ln(1f + abs(delta) / limit) * sign(delta)

/**
 * Smart velocity-aware iOS home indicator:
 * - Automatically cross-fades to dark ink over light backgrounds and white over dark backgrounds.
 * - Quick flick up OR drag up → Home
 * - Drag up & hold (~175ms) → live Recents trigger while holding with haptic pop
 * - Quick flick sideways OR drag sideways → Back / Previous app
 */
@Composable
fun NavBar(onAction: (Int) -> Unit, lightBackground: Boolean = false) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val lift = remember { Animatable(0f) }
    val side = remember { Animatable(0f) }
    var touching by remember { mutableStateOf(false) }
    val lastTap = remember { longArrayOf(0L) }

    val useDarkGlyph = when (Prefs.navColor) {
        1 -> false
        2 -> true
        else -> lightBackground
    }
    val targetBase = if (useDarkGlyph) InkDark else Color.White
    val animBase by animateColorAsState(targetBase, tween(260), label = "navSmartCol")
    val touchBoost by animateFloatAsState(if (touching) 1.05f else 1f, spring(0.65f, 520f), label = "navTouch")
    val effAlpha = (Prefs.navOpacity + if (touching) 0.12f else 0f).coerceIn(0.15f, 1f)
    val color = animBase.copy(alpha = effAlpha)
    val rimColor by animateColorAsState(
        if (useDarkGlyph) Color.White.copy(alpha = 0.25f) else Color.Black.copy(alpha = 0.18f),
        tween(260),
        label = "navRimCol"
    )

    if (Prefs.navStyle == 2) {
        ButtonsNav(color, useDarkGlyph) { haptic(view); onAction(it) }
        return
    }

    Box(
        Modifier.fillMaxWidth().height(Prefs.navZone.dp + Prefs.navBottom.dp)
            .pointerInput(Unit) {
                val distTh = 38.dp.toPx()
                val flickDistMin = 16.dp.toPx()
                val flickVelTh = 640.dp.toPx() // px/sec
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    touching = true
                    val vt = VelocityTracker()
                    vt.addPosition(down.uptimeMillis, down.position)
                    var tx = 0f; var ty = 0f
                    var moved = false
                    var actionFired = false
                    try {
                        while (true) {
                            val timeout = if (!moved) 450L else 175L
                            val ev = withTimeoutOrNull(timeout) { awaitPointerEvent() }
                            if (ev == null) {
                                if (!actionFired) {
                                    if (!moved) {
                                        actionFired = true
                                        NavAction.longPress().takeIf { it != 0 }?.let { haptic(view, true); onAction(it) }
                                    } else if (-ty > distTh * 0.95f && abs(tx) < -ty) {
                                        actionFired = true
                                        haptic(view, true)
                                        onAction(NavAction.RECENTS)
                                    }
                                }
                                continue
                            }
                            val c = ev.changes.firstOrNull() ?: break
                            vt.addPosition(c.uptimeMillis, c.position)
                            if (!c.pressed) break
                            val d = c.positionChange()
                            c.consume()
                            tx += d.x; ty += d.y
                            if (abs(tx) + abs(ty) > viewConfiguration.touchSlop) moved = true
                            scope.launch { lift.snapTo((-ty).coerceAtLeast(0f)) }
                            scope.launch { side.snapTo(tx) }
                        }
                    } finally {
                        touching = false
                    }
                    val vel = vt.calculateVelocity()
                    scope.launch { lift.animateTo(0f, spring(0.72f, 520f)) }
                    scope.launch { side.animateTo(0f, spring(0.72f, 520f)) }

                    val up = -ty
                    val upVel = -vel.y
                    val sideVel = abs(vel.x)
                    val fastUp = up > flickDistMin && upVel > flickVelTh && up >= abs(tx) * 0.7f
                    val fastSide = abs(tx) > flickDistMin && sideVel > flickVelTh && abs(tx) > up

                    when {
                        actionFired -> Unit
                        fastUp || (up > distTh && up >= abs(tx) * 0.75f) -> {
                            haptic(view)
                            onAction(NavAction.HOME)
                        }
                        fastSide || abs(tx) > distTh -> {
                            NavAction.side().takeIf { it != 0 }?.let { haptic(view); onAction(it) }
                        }
                        !moved -> {
                            if (down.uptimeMillis - lastTap[0] < 320) {
                                lastTap[0] = 0
                                NavAction.doubleTap().takeIf { it != 0 }?.let { haptic(view, true); onAction(it) }
                            } else lastTap[0] = down.uptimeMillis
                        }
                    }
                }
            },
        contentAlignment = Alignment.BottomCenter
    ) {
        val glass = Prefs.navStyle == 1
        val thick = if (glass) Prefs.navThickness.dp + 4.dp else Prefs.navThickness.dp
        val glassBorder = if (useDarkGlyph) InkDark.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.52f)
        Box(
            Modifier.padding(bottom = Prefs.navBottom.dp)
                .graphicsLayer {
                    translationY = -rubberBand(lift.value, 26.dp.toPx())
                    translationX = rubberBand(side.value, 36.dp.toPx())
                    val sx = touchBoost + (abs(side.value) / 1100f).coerceAtMost(0.14f)
                    val sy = touchBoost + (lift.value / 850f).coerceAtMost(0.24f)
                    scaleX = sx; scaleY = sy
                }
                .width(Prefs.navWidth.dp).height(thick)
                .shadow(if (glass) 5.dp else 0.dp, CircleShape)
                .then(
                    if (glass) Modifier.background(color.copy(alpha = color.alpha * 0.38f), CircleShape)
                        .border(1.dp, glassBorder, CircleShape)
                    else Modifier
                        .border(0.6.dp, rimColor, CircleShape)
                        .background(color, CircleShape)
                )
        )
    }
}

@Composable
private fun ButtonsNav(color: Color, darkGlyph: Boolean, onAction: (Int) -> Unit) {
    val capsuleBg by animateColorAsState(
        if (darkGlyph) Color(0x24000000) else Color(0x55000000),
        tween(260),
        label = "btnBg"
    )
    val capsuleBorder by animateColorAsState(
        if (darkGlyph) Color(0x33000000) else Color(0x55FFFFFF),
        tween(260),
        label = "btnBorder"
    )
    Box(
        Modifier.fillMaxWidth().height(48.dp + Prefs.navBottom.dp).padding(bottom = Prefs.navBottom.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            Modifier.width(Prefs.navWidth.dp + 90.dp).height(44.dp)
                .shadow(8.dp, CircleShape)
                .background(capsuleBg, CircleShape)
                .border(1.dp, capsuleBorder, CircleShape),
            horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically
        ) {
            for (k in listOf(NavAction.BACK, NavAction.HOME, NavAction.RECENTS)) {
                Box(
                    Modifier.size(44.dp).pressable(
                        onLongClick = if (k == NavAction.HOME) ({ NavAction.longPress().takeIf { it != 0 }?.let(onAction) }) else null
                    ) { onAction(k) },
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(Modifier.size(18.dp)) {
                        val sw = 2.2.dp.toPx()
                        when (k) {
                            NavAction.BACK -> {
                                drawLine(color, Offset(size.width * 0.65f, 0f), Offset(size.width * 0.25f, size.height / 2), sw, StrokeCap.Round)
                                drawLine(color, Offset(size.width * 0.25f, size.height / 2), Offset(size.width * 0.65f, size.height), sw, StrokeCap.Round)
                            }
                            NavAction.HOME -> drawCircle(color, size.minDimension / 2 - sw, style = Stroke(sw))
                            else -> drawRoundRect(
                                color, Offset(sw, sw), size.copy(size.width - sw * 2, size.height - sw * 2),
                                CornerRadius(4.dp.toPx()), style = Stroke(sw)
                            )
                        }
                    }
                }
            }
        }
    }
}
