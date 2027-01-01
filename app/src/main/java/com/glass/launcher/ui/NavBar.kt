package com.glass.launcher.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.glass.launcher.core.Prefs
import kotlinx.coroutines.launch
import kotlin.math.abs

object NavAction {
    const val HOME = 1; const val BACK = 2; const val RECENTS = 3; const val PREV_APP = 4
    const val LOCK = 5; const val NOTIFS = 6; const val QUICK = 7; const val POWER = 8

    fun doubleTap(i: Int = Prefs.navDoubleTap) = when (i) { 1 -> LOCK; 2 -> NOTIFS; 3 -> QUICK; else -> 0 }
    fun longPress(i: Int = Prefs.navLongPress) = when (i) { 1 -> RECENTS; 2 -> NOTIFS; 3 -> POWER; else -> 0 }
    fun side(i: Int = Prefs.navSideSwipe) = when (i) { 0 -> BACK; 1 -> PREV_APP; else -> 0 }
}

/**
 * Smart iOS home indicator:
 * - Automatically cross-fades to dark ink when over a light background and white when over a dark background.
 * - Swipe up → Home · Swipe up & hold (~185ms) → live Recents trigger · Swipe sideways → Back / Last app.
 */
@Composable
fun NavBar(onAction: (Int) -> Unit, lightBackground: Boolean = false) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val lift = remember { Animatable(0f) }
    val side = remember { Animatable(0f) }
    val lastTap = remember { longArrayOf(0L) }

    val useDarkGlyph = when (Prefs.navColor) {
        1 -> false
        2 -> true
        else -> lightBackground
    }
    val targetBase = if (useDarkGlyph) InkDark else Color.White
    val animBase by animateColorAsState(targetBase, tween(260), label = "navSmartCol")
    val color = animBase.copy(alpha = Prefs.navOpacity)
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
                val th = 42.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var tx = 0f; var ty = 0f
                    var moved = false
                    var actionFired = false
                    while (true) {
                        val timeout = if (!moved) 460L else 185L
                        val ev = withTimeoutOrNull(timeout) { awaitPointerEvent() }
                        if (ev == null) {
                            if (!actionFired) {
                                if (!moved) {
                                    actionFired = true
                                    NavAction.longPress().takeIf { it != 0 }?.let { haptic(view, true); onAction(it) }
                                } else if (-ty > th * 1.15f && abs(tx) < -ty) {
                                    actionFired = true
                                    haptic(view, true)
                                    onAction(NavAction.RECENTS)
                                }
                            }
                            continue
                        }
                        val c = ev.changes.firstOrNull() ?: break
                        if (!c.pressed) break
                        val d = c.positionChange(); c.consume()
                        tx += d.x; ty += d.y
                        if (abs(tx) + abs(ty) > viewConfiguration.touchSlop) moved = true
                        scope.launch { lift.snapTo((-ty).coerceAtLeast(0f)) }
                        scope.launch { side.snapTo(tx) }
                    }
                    scope.launch { lift.animateTo(0f, spring(0.58f, 480f)) }
                    scope.launch { side.animateTo(0f, spring(0.58f, 480f)) }
                    val up = -ty
                    when {
                        actionFired -> Unit
                        up > th && up >= abs(tx) * 0.8f -> {
                            haptic(view)
                            onAction(NavAction.HOME)
                        }
                        abs(tx) > th -> NavAction.side().takeIf { it != 0 }?.let { haptic(view); onAction(it) }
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
                    translationY = -lift.value * 0.24f
                    translationX = side.value * 0.32f
                    val sx = 1f + (abs(side.value) / 900f).coerceAtMost(0.18f) + (lift.value / 1100f).coerceAtMost(0.16f)
                    val sy = 1f + (lift.value / 700f).coerceAtMost(0.32f)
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
