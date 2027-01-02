package com.glass.launcher.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.glass.launcher.core.Prefs
import java.util.Locale

/**
 * Converts digits between Western ('0'..'9') and Eastern Arabic-Indic ('٠'..'٩')
 * according to [mode]:
 *  - 0: Auto (follows phone language)
 *  - 1: iOS Western (9:41)
 *  - 2: iOS Arabic  (٩:٤١)
 */
fun formatIosDigits(raw: String, mode: Int = Prefs.sbNumeralMode): String {
    val wantArabic = when (mode) {
        1 -> false
        2 -> true
        else -> Locale.getDefault().language == "ar"
    }
    val sb = StringBuilder(raw.length)
    for (c in raw) {
        when {
            wantArabic && c in '0'..'9' -> sb.append(('٠'.code + (c.code - '0'.code)).toChar())
            !wantArabic && c in '٠'..'٩' -> sb.append(('0'.code + (c.code - '٠'.code)).toChar())
            !wantArabic && c in '۰'..'۹' -> sb.append(('0'.code + (c.code - '۰'.code)).toChar())
            wantArabic && c in '۰'..'۹' -> sb.append(('٠'.code + (c.code - '۰'.code)).toChar())
            else -> sb.append(c)
        }
    }
    return sb.toString()
}

private fun iosGlyphAdvanceRatio(ch: Char): Float = when (ch) {
    ':' -> 0.28f
    '.' -> 0.26f
    ' ' -> 0.26f
    '1' -> 0.46f
    '4' -> 0.68f
    in '0'..'9' -> 0.64f
    '٠' -> 0.38f
    '١' -> 0.34f
    '٢', '٦' -> 0.60f
    '٣' -> 0.72f
    '٤', '٥', '٩' -> 0.60f
    '٧', '٨' -> 0.66f
    '%' -> 0.82f
    else -> 0.56f
}

/** Total width of [text] as a multiple of cap-height `H`. */
fun measureIosDigitsRatio(text: String, gapRatio: Float = 0.075f): Float {
    if (text.isEmpty()) return 0f
    var total = 0f
    text.forEachIndexed { idx, c ->
        total += iosGlyphAdvanceRatio(c)
        if (idx < text.lastIndex) total += gapRatio
    }
    return total
}

/**
 * Precision Cupertino `SF Pro` (0-9) & `SF Arabic` (٠-٩) vector numeral Composable:
 * immune to Android's Roboto / NotoSansArabic fallback, with vertically-centered circular `:` dots.
 */
@Composable
fun IosNumberText(
    rawText: String,
    color: Color,
    fontSize: TextUnit = 16.sp,
    bold: Boolean = true,
    numeralMode: Int = Prefs.sbNumeralMode,
    subtleShadow: Boolean = false,
    gapRatio: Float = 0.075f,
    modifier: Modifier = Modifier,
) {
    val text = formatIosDigits(rawText, numeralMode)
    val density = LocalDensity.current
    // Cap-height tuned so 16.sp matches iOS Status Bar SF Pro Semibold visual height
    val capH = with(density) { (fontSize.toDp() * 0.76f) }
    val padDp = with(density) { (fontSize.toDp() * 0.14f) }
    val widthRatio = measureIosDigitsRatio(text, gapRatio).coerceAtLeast(0.3f)
    val totalW = capH * widthRatio + padDp * 2
    val totalH = capH + padDp * 2

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Canvas(modifier.size(totalW, totalH)) {
            val hPx = capH.toPx()
            val ox = padDp.toPx()
            val oy = padDp.toPx()
            if (subtleShadow) {
                val shOff = (hPx * 0.045f).coerceAtLeast(0.8f)
                drawIosDigitsSequence(
                    text = text,
                    startX = ox,
                    topY = oy + shOff,
                    capH = hPx,
                    color = Color(0x42000000),
                    bold = bold,
                    gapRatio = gapRatio
                )
            }
            drawIosDigitsSequence(
                text = text,
                startX = ox,
                topY = oy,
                capH = hPx,
                color = color,
                bold = bold,
                gapRatio = gapRatio
            )
        }
    }
}

/** Draws [rawText] centered inside `[boxLeft..boxLeft+boxW, boxTop..boxTop+boxH]` (e.g. inside BatteryIcon). */
fun DrawScope.drawIosDigitsCentered(
    rawText: String,
    boxLeft: Float,
    boxTop: Float,
    boxW: Float,
    boxH: Float,
    capH: Float,
    color: Color,
    bold: Boolean = true,
    numeralMode: Int = Prefs.sbNumeralMode,
    gapRatio: Float = 0.065f,
    blendMode: BlendMode = DrawScope.DefaultBlendMode,
) {
    val text = formatIosDigits(rawText, numeralMode)
    val wPx = measureIosDigitsRatio(text, gapRatio) * capH
    val sx = boxLeft + (boxW - wPx) / 2f
    val sy = boxTop + (boxH - capH) / 2f
    drawIosDigitsSequence(
        text = text,
        startX = sx,
        topY = sy,
        capH = capH,
        color = color,
        bold = bold,
        gapRatio = gapRatio,
        blendMode = blendMode
    )
}

fun DrawScope.drawIosDigitsSequence(
    text: String,
    startX: Float,
    topY: Float,
    capH: Float,
    color: Color,
    bold: Boolean = true,
    gapRatio: Float = 0.075f,
    blendMode: BlendMode = DrawScope.DefaultBlendMode,
) {
    var cx = startX
    for (ch in text) {
        drawIosSingleGlyph(ch, cx, topY, capH, color, bold, blendMode)
        cx += (iosGlyphAdvanceRatio(ch) + gapRatio) * capH
    }
}

private fun DrawScope.drawIosSingleGlyph(
    ch: Char,
    ox: Float,
    oy: Float,
    H: Float,
    color: Color,
    bold: Boolean,
    blend: BlendMode,
) {
    val w = iosGlyphAdvanceRatio(ch) * H
    val sw = (if (bold) 0.146f else 0.112f) * H
    val flatStroke = Stroke(width = sw, cap = StrokeCap.Butt, join = StrokeJoin.Round)
    val roundStroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)

    when (ch) {
        ':' -> {
            val r = (if (bold) 0.088f else 0.072f) * H
            val cx = ox + w * 0.50f
            drawCircle(color, r, Offset(cx, oy + H * 0.35f), blendMode = blend)
            drawCircle(color, r, Offset(cx, oy + H * 0.75f), blendMode = blend)
        }
        '.' -> {
            val r = (if (bold) 0.088f else 0.072f) * H
            drawCircle(color, r, Offset(ox + w * 0.50f, oy + H * 0.86f), blendMode = blend)
        }
        // ================= APPLE SF ARABIC (٠-٩) =================
        '٠' -> {
            val cx = ox + w * 0.50f
            val cy = oy + H * 0.58f
            val rx = H * (if (bold) 0.150f else 0.130f)
            val ry = H * (if (bold) 0.156f else 0.135f)
            val p = Path().apply {
                moveTo(cx, cy - ry)
                lineTo(cx + rx, cy)
                lineTo(cx, cy + ry)
                lineTo(cx - rx, cy)
                close()
            }
            drawPath(p, color, style = Fill, blendMode = blend)
        }
        '١' -> {
            val hw = sw * 0.52f
            val p = Path().apply {
                moveTo(ox + w * 0.44f - hw, oy + H * 0.07f)
                lineTo(ox + w * 0.44f + hw, oy + H * 0.07f)
                lineTo(ox + w * 0.56f + hw, oy + H * 0.93f)
                lineTo(ox + w * 0.56f - hw, oy + H * 0.93f)
                close()
            }
            drawPath(p, color, style = Fill, blendMode = blend)
        }
        '٢' -> {
            val cup = Path().apply {
                moveTo(ox + w * 0.85f, oy + H * 0.07f)
                cubicTo(ox + w * 0.85f, oy + H * 0.31f, ox + w * 0.54f, oy + H * 0.35f, ox + w * 0.21f, oy + H * 0.34f)
            }
            drawPath(cup, color, style = flatStroke, blendMode = blend)
            val hw = sw * 0.50f
            val stem = Path().apply {
                moveTo(ox + w * 0.20f - hw, oy + H * 0.07f)
                lineTo(ox + w * 0.20f + hw, oy + H * 0.07f)
                lineTo(ox + w * 0.27f + hw, oy + H * 0.93f)
                lineTo(ox + w * 0.27f - hw, oy + H * 0.93f)
                close()
            }
            drawPath(stem, color, style = Fill, blendMode = blend)
        }
        '٣' -> {
            val hw = sw * 0.50f
            val stem = Path().apply {
                moveTo(ox + w * 0.17f - hw, oy + H * 0.07f)
                lineTo(ox + w * 0.17f + hw, oy + H * 0.07f)
                lineTo(ox + w * 0.23f + hw, oy + H * 0.93f)
                lineTo(ox + w * 0.23f - hw, oy + H * 0.93f)
                close()
            }
            drawPath(stem, color, style = Fill, blendMode = blend)

            val cup1 = Path().apply {
                moveTo(ox + w * 0.18f, oy + H * 0.28f)
                cubicTo(ox + w * 0.24f, oy + H * 0.37f, ox + w * 0.48f, oy + H * 0.37f, ox + w * 0.53f, oy + H * 0.24f)
                lineTo(ox + w * 0.53f, oy + H * 0.07f)
            }
            drawPath(cup1, color, style = flatStroke, blendMode = blend)

            val cup2 = Path().apply {
                moveTo(ox + w * 0.53f, oy + H * 0.24f)
                cubicTo(ox + w * 0.58f, oy + H * 0.37f, ox + w * 0.82f, oy + H * 0.37f, ox + w * 0.87f, oy + H * 0.23f)
                lineTo(ox + w * 0.87f, oy + H * 0.07f)
            }
            drawPath(cup2, color, style = flatStroke, blendMode = blend)
        }
        '٤' -> {
            val p = Path().apply {
                moveTo(ox + w * 0.78f, oy + H * 0.14f)
                cubicTo(ox + w * 0.40f, oy + H * 0.07f, ox + w * 0.19f, oy + H * 0.21f, ox + w * 0.20f, oy + H * 0.33f)
                cubicTo(ox + w * 0.21f, oy + H * 0.46f, ox + w * 0.44f, oy + H * 0.49f, ox + w * 0.67f, oy + H * 0.49f)
                cubicTo(ox + w * 0.35f, oy + H * 0.49f, ox + w * 0.17f, oy + H * 0.60f, ox + w * 0.19f, oy + H * 0.74f)
                cubicTo(ox + w * 0.21f, oy + H * 0.89f, ox + w * 0.48f, oy + H * 0.91f, ox + w * 0.86f, oy + H * 0.87f)
            }
            drawPath(p, color, style = flatStroke, blendMode = blend)
        }
        '٥' -> {
            val p = Path().apply {
                moveTo(ox + w * 0.50f, oy + H * 0.19f)
                cubicTo(ox + w * 0.78f, oy + H * 0.25f, ox + w * 0.86f, oy + H * 0.47f, ox + w * 0.84f, oy + H * 0.64f)
                cubicTo(ox + w * 0.82f, oy + H * 0.83f, ox + w * 0.68f, oy + H * 0.90f, ox + w * 0.50f, oy + H * 0.90f)
                cubicTo(ox + w * 0.32f, oy + H * 0.90f, ox + w * 0.18f, oy + H * 0.83f, ox + w * 0.16f, oy + H * 0.64f)
                cubicTo(ox + w * 0.14f, oy + H * 0.47f, ox + w * 0.22f, oy + H * 0.25f, ox + w * 0.50f, oy + H * 0.19f)
                close()
            }
            drawPath(p, color, style = Stroke(width = sw * 0.95f, cap = StrokeCap.Round, join = StrokeJoin.Round), blendMode = blend)
        }
        '٦' -> {
            val p = Path().apply {
                moveTo(ox + w * 0.10f, oy + H * 0.14f)
                lineTo(ox + w * 0.72f, oy + H * 0.14f)
                quadraticTo(ox + w * 0.80f, oy + H * 0.14f, ox + w * 0.81f, oy + H * 0.24f)
                lineTo(ox + w * 0.84f, oy + H * 0.93f)
            }
            drawPath(p, color, style = flatStroke, blendMode = blend)
        }
        '٧' -> {
            val hw = sw * 0.56f
            val p = Path().apply {
                moveTo(ox + w * 0.08f, oy + H * 0.07f)
                lineTo(ox + w * 0.08f + hw * 2f, oy + H * 0.07f)
                lineTo(ox + w * 0.50f, oy + H * 0.72f)
                lineTo(ox + w * 0.92f - hw * 2f, oy + H * 0.07f)
                lineTo(ox + w * 0.92f, oy + H * 0.07f)
                lineTo(ox + w * 0.50f + hw * 0.85f, oy + H * 0.93f)
                lineTo(ox + w * 0.50f - hw * 0.85f, oy + H * 0.93f)
                close()
            }
            drawPath(p, color, style = Fill, blendMode = blend)
        }
        '٨' -> {
            val hw = sw * 0.56f
            val p = Path().apply {
                moveTo(ox + w * 0.50f - hw * 0.85f, oy + H * 0.07f)
                lineTo(ox + w * 0.50f + hw * 0.85f, oy + H * 0.07f)
                lineTo(ox + w * 0.92f, oy + H * 0.93f)
                lineTo(ox + w * 0.92f - hw * 2f, oy + H * 0.93f)
                lineTo(ox + w * 0.50f, oy + H * 0.28f)
                lineTo(ox + w * 0.08f + hw * 2f, oy + H * 0.93f)
                lineTo(ox + w * 0.08f, oy + H * 0.93f)
                close()
            }
            drawPath(p, color, style = Fill, blendMode = blend)
        }
        '٩' -> {
            val cx = ox + w * 0.49f
            val cy = oy + H * 0.29f
            val rx = w * 0.32f
            val ry = H * 0.20f
            drawOval(color, Offset(cx - rx, cy - ry), Size(rx * 2f, ry * 2f), style = flatStroke, blendMode = blend)
            val stem = Path().apply {
                moveTo(ox + w * 0.81f, oy + H * 0.28f)
                lineTo(ox + w * 0.83f, oy + H * 0.93f)
            }
            drawPath(stem, color, style = flatStroke, blendMode = blend)
        }

        // ================= APPLE SF PRO (0-9) =================
        '0' -> {
            val l = ox + w * 0.14f
            val r = ox + w * 0.86f
            val t = oy + H * 0.08f
            val b = oy + H * 0.92f
            val mx = (l + r) / 2f
            val my = (t + b) / 2f
            val p = Path().apply {
                moveTo(mx, t)
                cubicTo(r - w * 0.02f, t, r, oy + H * 0.26f, r, my)
                cubicTo(r, oy + H * 0.74f, r - w * 0.02f, b, mx, b)
                cubicTo(l + w * 0.02f, b, l, oy + H * 0.74f, l, my)
                cubicTo(l, oy + H * 0.26f, l + w * 0.02f, t, mx, t)
                close()
            }
            drawPath(p, color, style = roundStroke, blendMode = blend)
        }
        '1' -> {
            val p = Path().apply {
                moveTo(ox + w * 0.16f, oy + H * 0.26f)
                quadraticTo(ox + w * 0.41f, oy + H * 0.20f, ox + w * 0.60f, oy + H * 0.08f)
                lineTo(ox + w * 0.64f, oy + H * 0.08f)
                lineTo(ox + w * 0.64f, oy + H * 0.93f)
            }
            drawPath(p, color, style = flatStroke, blendMode = blend)
        }
        '2' -> {
            val p = Path().apply {
                moveTo(ox + w * 0.15f, oy + H * 0.30f)
                cubicTo(ox + w * 0.16f, oy + H * 0.12f, ox + w * 0.32f, oy + H * 0.08f, ox + w * 0.51f, oy + H * 0.08f)
                cubicTo(ox + w * 0.72f, oy + H * 0.08f, ox + w * 0.85f, oy + H * 0.18f, ox + w * 0.85f, oy + H * 0.31f)
                cubicTo(ox + w * 0.85f, oy + H * 0.46f, ox + w * 0.68f, oy + H * 0.58f, ox + w * 0.17f, oy + H * 0.89f)
                lineTo(ox + w * 0.88f, oy + H * 0.89f)
            }
            drawPath(p, color, style = flatStroke, blendMode = blend)
        }
        '3' -> {
            val top = Path().apply {
                moveTo(ox + w * 0.17f, oy + H * 0.25f)
                cubicTo(ox + w * 0.20f, oy + H * 0.11f, ox + w * 0.34f, oy + H * 0.08f, ox + w * 0.51f, oy + H * 0.08f)
                cubicTo(ox + w * 0.71f, oy + H * 0.08f, ox + w * 0.83f, oy + H * 0.17f, ox + w * 0.83f, oy + H * 0.29f)
                cubicTo(ox + w * 0.83f, oy + H * 0.41f, ox + w * 0.70f, oy + H * 0.48f, ox + w * 0.41f, oy + H * 0.48f)
            }
            drawPath(top, color, style = flatStroke, blendMode = blend)

            val btm = Path().apply {
                moveTo(ox + w * 0.43f, oy + H * 0.48f)
                cubicTo(ox + w * 0.73f, oy + H * 0.48f, ox + w * 0.86f, oy + H * 0.57f, ox + w * 0.86f, oy + H * 0.72f)
                cubicTo(ox + w * 0.86f, oy + H * 0.86f, ox + w * 0.71f, oy + H * 0.92f, ox + w * 0.50f, oy + H * 0.92f)
                cubicTo(ox + w * 0.31f, oy + H * 0.92f, ox + w * 0.16f, oy + H * 0.84f, ox + w * 0.14f, oy + H * 0.72f)
            }
            drawPath(btm, color, style = flatStroke, blendMode = blend)
        }
        '4' -> {
            val s4 = Stroke(width = sw * 0.94f, cap = StrokeCap.Butt, join = StrokeJoin.Round)
            val arm = Path().apply {
                moveTo(ox + w * 0.91f, oy + H * 0.68f)
                lineTo(ox + w * 0.12f, oy + H * 0.68f)
                lineTo(ox + w * 0.12f, oy + H * 0.63f)
                lineTo(ox + w * 0.65f, oy + H * 0.10f)
            }
            drawPath(arm, color, style = s4, blendMode = blend)
            // Crisp horizontal-cut vertical stem
            val stemW = sw * 0.94f
            drawRect(
                color = color,
                topLeft = Offset(ox + w * 0.68f - stemW / 2f, oy + H * 0.07f),
                size = Size(stemW, H * 0.86f),
                blendMode = blend
            )
        }
        '5' -> {
            val p = Path().apply {
                moveTo(ox + w * 0.82f, oy + H * 0.11f)
                lineTo(ox + w * 0.25f, oy + H * 0.11f)
                lineTo(ox + w * 0.20f, oy + H * 0.49f)
                cubicTo(ox + w * 0.29f, oy + H * 0.41f, ox + w * 0.40f, oy + H * 0.39f, ox + w * 0.53f, oy + H * 0.39f)
                cubicTo(ox + w * 0.73f, oy + H * 0.39f, ox + w * 0.86f, oy + H * 0.51f, ox + w * 0.86f, oy + H * 0.67f)
                cubicTo(ox + w * 0.86f, oy + H * 0.84f, ox + w * 0.71f, oy + H * 0.92f, ox + w * 0.50f, oy + H * 0.92f)
                cubicTo(ox + w * 0.31f, oy + H * 0.92f, ox + w * 0.17f, oy + H * 0.84f, ox + w * 0.15f, oy + H * 0.72f)
            }
            drawPath(p, color, style = flatStroke, blendMode = blend)
        }
        '6' -> {
            val p = Path().apply {
                moveTo(ox + w * 0.82f, oy + H * 0.24f)
                cubicTo(ox + w * 0.78f, oy + H * 0.12f, ox + w * 0.67f, oy + H * 0.08f, ox + w * 0.53f, oy + H * 0.08f)
                cubicTo(ox + w * 0.27f, oy + H * 0.08f, ox + w * 0.14f, oy + H * 0.30f, ox + w * 0.14f, oy + H * 0.65f)
            }
            drawPath(p, color, style = flatStroke, blendMode = blend)
            val cx = ox + w * 0.50f
            val cy = oy + H * 0.65f
            val rx = w * 0.36f
            val ry = H * 0.27f
            drawOval(color, Offset(cx - rx, cy - ry), Size(rx * 2f, ry * 2f), style = flatStroke, blendMode = blend)
        }
        '7' -> {
            val p = Path().apply {
                moveTo(ox + w * 0.12f, oy + H * 0.11f)
                lineTo(ox + w * 0.86f, oy + H * 0.11f)
                lineTo(ox + w * 0.86f, oy + H * 0.16f)
                cubicTo(ox + w * 0.67f, oy + H * 0.42f, ox + w * 0.51f, oy + H * 0.68f, ox + w * 0.40f, oy + H * 0.93f)
            }
            drawPath(p, color, style = flatStroke, blendMode = blend)
        }
        '8' -> {
            val cx = ox + w * 0.50f
            drawOval(color, Offset(cx - w * 0.32f, oy + H * 0.08f), Size(w * 0.64f, H * 0.39f), style = roundStroke, blendMode = blend)
            drawOval(color, Offset(cx - w * 0.36f, oy + H * 0.47f), Size(w * 0.72f, H * 0.45f), style = roundStroke, blendMode = blend)
        }
        '9' -> {
            val cx = ox + w * 0.50f
            val cy = oy + H * 0.35f
            val rx = w * 0.36f
            val ry = H * 0.27f
            drawOval(color, Offset(cx - rx, cy - ry), Size(rx * 2f, ry * 2f), style = flatStroke, blendMode = blend)
            val p = Path().apply {
                moveTo(ox + w * 0.86f, oy + H * 0.35f)
                cubicTo(ox + w * 0.86f, oy + H * 0.70f, ox + w * 0.73f, oy + H * 0.92f, ox + w * 0.47f, oy + H * 0.92f)
                cubicTo(ox + w * 0.33f, oy + H * 0.92f, ox + w * 0.22f, oy + H * 0.88f, ox + w * 0.18f, oy + H * 0.76f)
            }
            drawPath(p, color, style = flatStroke, blendMode = blend)
        }
        '%' -> {
            val thin = Stroke(width = sw * 0.74f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawOval(color, Offset(ox + w * 0.08f, oy + H * 0.10f), Size(w * 0.30f, H * 0.30f), style = thin, blendMode = blend)
            drawOval(color, Offset(ox + w * 0.62f, oy + H * 0.60f), Size(w * 0.30f, H * 0.30f), style = thin, blendMode = blend)
            drawLine(color, Offset(ox + w * 0.80f, oy + H * 0.12f), Offset(ox + w * 0.20f, oy + H * 0.88f), strokeWidth = sw * 0.74f, cap = StrokeCap.Round, blendMode = blend)
        }
    }
}
