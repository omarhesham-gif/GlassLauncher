package com.glass.launcher.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glass.launcher.core.Prefs
import com.glass.launcher.core.SystemState
import com.glass.launcher.core.tr
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val BatteryRed = Color(0xFFFF3B30)
val BatteryYellow = Color(0xFFFFCC00)
val InkDark = Color(0xFF121215)

@Composable
fun rememberNow(): Long {
    val now by produceState(System.currentTimeMillis()) {
        while (true) { value = System.currentTimeMillis(); delay(1000L - value % 1000L + 5) }
    }
    return now
}

fun timeText(t: Long, h24: Boolean = Prefs.sb24h): String =
    SimpleDateFormat(if (h24) "HH:mm" else "h:mm", Locale.US).format(Date(t))

// ------------------------------------------------------------------ icons
@Composable
fun CellIcon(level: Int, color: Color, modifier: Modifier = Modifier) = Canvas(modifier.size(18.dp, 12.dp)) {
    val bw = size.width / 5.2f; val gap = (size.width - bw * 4) / 3
    for (i in 0 until 4) {
        val h = size.height * (0.4f + 0.2f * i)
        drawRoundRect(
            color.copy(alpha = if (i < level) color.alpha else color.alpha * 0.28f),
            Offset(i * (bw + gap), size.height - h), Size(bw, h), CornerRadius(bw * 0.35f)
        )
    }
}

@Composable
fun WifiIcon(level: Int, color: Color, modifier: Modifier = Modifier) = Canvas(modifier.size(17.dp, 12.dp)) {
    val c = Offset(size.width / 2, size.height * 0.98f)
    val maxR = size.height * 0.98f
    val th = maxR * 0.2f
    val r0 = maxR * 0.33f
    drawArc(col(color, level >= 1), -135f, 90f, true, Offset(c.x - r0, c.y - r0), Size(r0 * 2, r0 * 2))
    for (i in 1..2) {
        val r = maxR * (0.33f + 0.335f * i) - th / 2
        drawArc(
            col(color, level >= i + 1), -135f, 90f, false, Offset(c.x - r, c.y - r), Size(r * 2, r * 2),
            style = Stroke(th, cap = StrokeCap.Round)
        )
    }
}

private fun col(c: Color, on: Boolean) = if (on) c else c.copy(alpha = c.alpha * 0.28f)

/** iOS battery: thin outline, nub, fill coloured by state, optional % knocked-out inside in SF digits. */
@Composable
fun BatteryIcon(level: Int, charging: Boolean, color: Color, percentInside: Boolean, modifier: Modifier = Modifier) {
    val numeralMode = Prefs.sbNumeralMode
    val fill = when {
        charging -> IosGreen
        SystemState.powerSave -> BatteryYellow
        level <= 20 -> BatteryRed
        else -> color
    }
    Canvas(modifier.size(27.dp, 13.dp).graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
        val nubW = size.width * 0.07f
        val bodyW = size.width - nubW - 1.dp.toPx()
        val r = CornerRadius(size.height * 0.32f)
        if (percentInside) {
            drawRoundRect(color.copy(alpha = 0.34f), Offset.Zero, Size(bodyW, size.height), r)
            drawRoundRect(fill, Offset.Zero, Size(bodyW * (level.coerceIn(4, 100) / 100f), size.height), r)
            val capH = size.height * 0.60f
            when {
                fill == color -> drawIosDigitsCentered(
                    rawText = "$level",
                    boxLeft = 0f,
                    boxTop = 0f,
                    boxW = bodyW,
                    boxH = size.height,
                    capH = capH,
                    color = Color.Black,
                    bold = true,
                    numeralMode = numeralMode,
                    blendMode = BlendMode.DstOut
                )
                fill == BatteryYellow -> drawIosDigitsCentered(
                    rawText = "$level",
                    boxLeft = 0f,
                    boxTop = 0f,
                    boxW = bodyW,
                    boxH = size.height,
                    capH = capH,
                    color = InkDark,
                    bold = true,
                    numeralMode = numeralMode
                )
                else -> drawIosDigitsCentered(
                    rawText = "$level",
                    boxLeft = 0f,
                    boxTop = 0f,
                    boxW = bodyW,
                    boxH = size.height,
                    capH = capH,
                    color = Color.White,
                    bold = true,
                    numeralMode = numeralMode
                )
            }
        } else {
            val sw = 1.dp.toPx()
            drawRoundRect(color.copy(alpha = 0.40f), Offset(sw / 2, sw / 2), Size(bodyW - sw, size.height - sw), r, style = Stroke(sw))
            val pad = 2.dp.toPx()
            drawRoundRect(fill, Offset(pad, pad), Size((bodyW - pad * 2) * level / 100f, size.height - pad * 2), CornerRadius(r.x * 0.6f))
        }
        drawRoundRect(
            color.copy(alpha = 0.40f), Offset(size.width - nubW, size.height * 0.33f),
            Size(nubW, size.height * 0.34f), CornerRadius(nubW)
        )
    }
}

@Composable
fun BoltIcon(color: Color, modifier: Modifier = Modifier) = Canvas(modifier.size(7.dp, 11.dp)) {
    val w = size.width; val h = size.height
    drawPath(Path().apply {
        moveTo(w * 0.62f, 0f); lineTo(0f, h * 0.58f); lineTo(w * 0.45f, h * 0.58f)
        lineTo(w * 0.35f, h); lineTo(w, h * 0.4f); lineTo(w * 0.55f, h * 0.4f); close()
    }, color)
}

@Composable
fun MoonIcon(color: Color, modifier: Modifier = Modifier) =
    Canvas(modifier.size(11.dp).graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
        drawCircle(color, size.minDimension / 2)
        drawCircle(Color.Black, size.minDimension * 0.42f, Offset(size.width * 0.72f, size.height * 0.28f), blendMode = BlendMode.DstOut)
    }

@Composable
fun BellSlashIcon(color: Color, modifier: Modifier = Modifier) = Canvas(modifier.size(12.dp)) {
    val w = size.width; val h = size.height
    drawPath(Path().apply {
        moveTo(w * 0.5f, h * 0.08f)
        cubicTo(w * 0.22f, h * 0.08f, w * 0.2f, h * 0.35f, w * 0.2f, h * 0.55f)
        lineTo(w * 0.08f, h * 0.75f); lineTo(w * 0.92f, h * 0.75f); lineTo(w * 0.8f, h * 0.55f)
        cubicTo(w * 0.8f, h * 0.35f, w * 0.78f, h * 0.08f, w * 0.5f, h * 0.08f); close()
    }, color)
    drawCircle(color, w * 0.11f, Offset(w * 0.5f, h * 0.86f))
    drawLine(color, Offset(w * 0.05f, h * 0.05f), Offset(w * 0.95f, h * 0.95f), 1.6.dp.toPx(), StrokeCap.Round)
}

@Composable
fun BellIcon(color: Color, modifier: Modifier = Modifier) = Canvas(modifier.size(12.dp)) {
    val w = size.width; val h = size.height
    drawPath(Path().apply {
        moveTo(w * 0.5f, h * 0.08f)
        cubicTo(w * 0.22f, h * 0.08f, w * 0.2f, h * 0.35f, w * 0.2f, h * 0.58f)
        lineTo(w * 0.08f, h * 0.76f); lineTo(w * 0.92f, h * 0.76f); lineTo(w * 0.8f, h * 0.58f)
        cubicTo(w * 0.8f, h * 0.35f, w * 0.78f, h * 0.08f, w * 0.5f, h * 0.08f); close()
    }, color)
    drawCircle(color, w * 0.12f, Offset(w * 0.5f, h * 0.87f))
}

@Composable
fun TorchIcon(color: Color, modifier: Modifier = Modifier) = Canvas(modifier.size(14.dp, 16.dp)) {
    val w = size.width; val h = size.height
    drawRoundRect(color, Offset(w * 0.2f, 0f), Size(w * 0.6f, h * 0.22f), CornerRadius(2.dp.toPx()))
    drawPath(Path().apply {
        moveTo(w * 0.22f, h * 0.26f); lineTo(w * 0.78f, h * 0.26f)
        lineTo(w * 0.64f, h * 0.48f); lineTo(w * 0.64f, h * 0.96f)
        lineTo(w * 0.36f, h * 0.96f); lineTo(w * 0.36f, h * 0.48f); close()
    }, color)
}

@Composable
fun HeadsetIcon(color: Color, modifier: Modifier = Modifier) = Canvas(modifier.size(16.dp)) {
    val w = size.width; val h = size.height
    val sw = 2.dp.toPx()
    drawArc(color, 180f, 180f, false, Offset(sw, sw), Size(w - sw * 2, h * 0.85f), style = Stroke(sw, cap = StrokeCap.Round))
    drawRoundRect(color, Offset(sw * 0.4f, h * 0.48f), Size(w * 0.22f, h * 0.42f), CornerRadius(3.dp.toPx()))
    drawRoundRect(color, Offset(w - w * 0.22f - sw * 0.4f, h * 0.48f), Size(w * 0.22f, h * 0.42f), CornerRadius(3.dp.toPx()))
}

// ------------------------------------------------------------------ status bar
private fun isTokenVisible(token: String): Boolean = when (token) {
    "time" -> Prefs.sbTime
    "silent" -> Prefs.sbSilent && (SystemState.dnd || SystemState.silent)
    "cell" -> Prefs.sbCell
    "wifi" -> Prefs.sbWifi && (SystemState.wifiOn || (SystemState.mobileData && !SystemState.airplane))
    "battery" -> Prefs.sbBattery
    else -> false
}

@Composable
private fun StatusToken(token: String, now: Long, color: Color, textShadow: Shadow?) {
    when (token) {
        "time" -> IosNumberText(
            rawText = timeText(now),
            color = color,
            fontSize = 16.5.sp,
            bold = Prefs.sbBoldTime,
            subtleShadow = textShadow != null,
        )
        "silent" -> {
            if (SystemState.dnd) MoonIcon(color)
            else if (SystemState.silent) BellSlashIcon(color)
        }
        "cell" -> when {
            SystemState.airplane -> BasicText("✈", style = TextStyle(color = color, fontSize = 13.sp, shadow = textShadow))
            !SystemState.hasSim -> BasicText(tr("No SIM", "لا شريحة"), maxLines = 1, style = TextStyle(color = color, fontSize = 11.sp, fontWeight = FontWeight.Medium, shadow = textShadow))
            else -> CellIcon(SystemState.cellLevel, color)
        }
        "wifi" -> {
            if (SystemState.wifiOn) WifiIcon(SystemState.wifiLevel, color)
            else if (SystemState.mobileData && !SystemState.airplane) {
                BasicText(SystemState.mobileType, maxLines = 1, style = TextStyle(color = color, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, shadow = textShadow))
            }
        }
        "battery" -> Row(verticalAlignment = Alignment.CenterVertically) {
            if (Prefs.sbPercent == 2) {
                IosNumberText(
                    rawText = "${SystemState.battery}%",
                    color = color,
                    fontSize = 13.sp,
                    bold = true,
                    subtleShadow = textShadow != null,
                )
                Spacer(Modifier.width(4.dp))
            }
            BatteryIcon(SystemState.battery, SystemState.charging, color, Prefs.sbPercent == 1)
            if (SystemState.charging) { Spacer(Modifier.width(1.5.dp)); BoltIcon(IosGreen) }
        }
    }
}

/**
 * Smart iOS Status Bar:
 * - Smoothly cross-fades between light (white) and dark (ink-black) based on live background luminance.
 * - Fully customizable Left/Right icon assignment, ordering, wing alignment, spacing, and X/Y offsets.
 */
@Composable
fun StatusBar(
    color: Color,
    modifier: Modifier = Modifier,
    height: Float = 48f,
    centerGapDp: Float = Prefs.islandWidth + Prefs.sbIslandGap,
    subtleShadow: Boolean = false,
) {
    val now = rememberNow()
    val animColor by animateColorAsState(color, tween(260), label = "sbSmartCol")
    val s = Prefs.sbScale
    val isLightGlyphs = (animColor.red + animColor.green + animColor.blue) > 1.5f
    val textShadow = if (subtleShadow && isLightGlyphs) Shadow(Color(0x45000000), Offset(0f, 0.8f), 2.5f) else null

    val leftTokens = Prefs.sbLeftItems.filter { isTokenVisible(it) }
    val rightTokens = Prefs.sbRightItems.filter { it !in Prefs.sbLeftItems && isTokenVisible(it) }
    val leftAlign = when (Prefs.sbWingAlign) {
        1 -> Alignment.Start
        2 -> Alignment.End
        else -> Alignment.CenterHorizontally
    }
    val rightAlign = when (Prefs.sbWingAlign) {
        1 -> Alignment.End
        2 -> Alignment.Start
        else -> Alignment.CenterHorizontally
    }
    val gap = Prefs.sbIconSpacing.dp

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier
                .fillMaxWidth()
                .height(height.dp)
                .padding(horizontal = Prefs.sbSidePadding.dp)
                .graphicsLayer {
                    translationX = Prefs.sbOffsetX.dp.toPx()
                    translationY = Prefs.sbOffsetY.dp.toPx()
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                Modifier.weight(1f).graphicsLayer { scaleX = s; scaleY = s },
                horizontalArrangement = Arrangement.spacedBy(gap, leftAlign),
                verticalAlignment = Alignment.CenterVertically
            ) {
                leftTokens.forEach { tok -> StatusToken(tok, now, animColor, textShadow) }
            }
            if (centerGapDp > 0f) Spacer(Modifier.width(centerGapDp.dp))
            Row(
                Modifier.weight(1f).graphicsLayer { scaleX = s; scaleY = s },
                horizontalArrangement = Arrangement.spacedBy(gap, rightAlign),
                verticalAlignment = Alignment.CenterVertically
            ) {
                rightTokens.forEach { tok -> StatusToken(tok, now, animColor, textShadow) }
            }
        }
    }
}

@Composable
fun FillBox(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize()) { content() }
