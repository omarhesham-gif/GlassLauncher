package com.glass.launcher.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glass.launcher.core.AppItem
import com.glass.launcher.core.Apps
import com.glass.launcher.core.Prefs
import com.glass.launcher.core.SystemState
import com.glass.launcher.core.tr
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ------------------------------------------------------------------ icon rendering
private fun tintMatrix(c: Color, boost: Float = 1.25f) = ColorMatrix(floatArrayOf(
    0.299f * c.red * boost, 0.587f * c.red * boost, 0.114f * c.red * boost, 0f, 0f,
    0.299f * c.green * boost, 0.587f * c.green * boost, 0.114f * c.green * boost, 0f, 0f,
    0.299f * c.blue * boost, 0.587f * c.blue * boost, 0.114f * c.blue * boost, 0f, 0f,
    0f, 0f, 0f, 1f, 0f
))

/** Draws an app icon in the chosen shape & style (Default / Dark / Tinted / Clear glass). */
@Composable
fun IconImage(app: AppItem, size: Dp, style: Int = Prefs.iconStyle) {
    val shape = iconShape()
    val darkBg = Brush.verticalGradient(listOf(Color(0xFF343437), Color(0xFF141416)))
    val content: @Composable () -> Unit = {
        val filter = when (style) {
            2 -> ColorFilter.colorMatrix(tintMatrix(Accent))
            3 -> ColorFilter.colorMatrix(tintMatrix(Color.White, 1.1f))
            else -> null
        }
        if (app.bg != null) {
            when (style) {
                0 -> Image(app.bg, null, Modifier.fillMaxSize())
                1, 2 -> Box(Modifier.fillMaxSize().background(darkBg))
            }
            Image(app.fg, null, Modifier.fillMaxSize(), colorFilter = filter)
        } else {
            when (style) {
                0 -> Box(Modifier.fillMaxSize().background(Color.White))
                1, 2 -> Box(Modifier.fillMaxSize().background(darkBg))
            }
            Image(app.fg, null, Modifier.fillMaxSize().padding(size * 0.1f), colorFilter = filter)
        }
    }
    if (style == 3) Glass(Modifier.size(size), shape, dark = true, tint = 0.05f, elevation = 4f) { content() }
    else Box(Modifier.size(size).graphicsLayer { this.shape = shape; clip = true; shadowElevation = 5f }) { content() }
}

@Composable
fun AppIcon(
    app: AppItem,
    labelColor: Color = Color.White,
    editing: Boolean = false,
    selected: Boolean = false,
    index: Int = 0,
    showLabel: Boolean = Prefs.showLabels,
    iconSize: Dp = Prefs.iconSize.dp,
    maxLabelWidth: Dp = iconSize + 22.dp,
    returnBounce: Float = 1f,
    onRemove: (() -> Unit)? = null,
    onLong: ((Rect) -> Unit)? = null,
    onClick: ((Rect) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    var bounds by remember { mutableStateOf(Rect.Zero) }
    val wiggle = if (editing) {
        val t = rememberInfiniteTransition(label = "j")
        t.animateFloat(-1.6f, 1.6f, infiniteRepeatable(tween(130 + index % 3 * 15), RepeatMode.Reverse), label = "r").value
    } else 0f

    // Column width equals iconSize so outer edges align cleanly with screen margins & widgets,
    // while the label can extend unbounded up to maxLabelWidth centered underneath.
    Column(
        Modifier.width(iconSize).graphicsLayer {
            rotationZ = wiggle
            scaleX = returnBounce
            scaleY = returnBounce
        },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(iconSize)
                .onGloballyPositioned { bounds = it.boundsInRoot() }
                .pressable(onLongClick = onLong?.let { { it(bounds) } }) {
                    if (onClick != null) onClick(bounds)
                    else Apps.launch(ctx, app, view, bounds)
                }
        ) {
            IconImage(app, iconSize)
            if (selected) Box(Modifier.size(iconSize).border(3.dp, Accent, iconShape()))
            if (editing && onRemove != null) {
                Box(
                    Modifier.offset((-6).dp, (-6).dp).size(22.dp).pressable { haptic(view); onRemove() }
                        .background(Color(0xE6EBEBF0), CircleShape),
                    contentAlignment = Alignment.Center
                ) { Box(Modifier.size(10.dp, 2.dp).background(Color.Black, CircleShape)) }
            }
        }
        if (showLabel) {
            Spacer(Modifier.height(5.dp))
            BasicText(
                app.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.wrapContentWidth(unbounded = true).widthIn(max = maxLabelWidth),
                style = TextStyle(
                    color = labelColor,
                    fontSize = Prefs.labelSize.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    shadow = if (labelColor == Color.White) Shadow(Color(0x80000000), Offset(0f, 1f), 3.5f) else null
                )
            )
        }
    }
}

// ------------------------------------------------------------------ widgets (iOS 2x2 squares + label)
@Composable
fun ClockWidget(size: Dp, labelColor: Color) {
    Column(Modifier.width(size), horizontalAlignment = Alignment.CenterHorizontally) {
        Glass(Modifier.size(size), RoundedCornerShape(24.dp)) {
            val now = rememberNow()
            val dark = isDark()
            Column(Modifier.fillMaxSize().padding(15.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Txt(SimpleDateFormat("EEEE", Locale.getDefault()).format(Date(now)), 12.5f, Color(0xFFFF453A), FontWeight.SemiBold, maxLines = 1)
                        Txt(SimpleDateFormat("MMM", Locale.getDefault()).format(Date(now)), 12f, subTextColor(), FontWeight.Medium, maxLines = 1)
                    }
                    Spacer(Modifier.height(3.dp))
                    IosNumberText(
                        rawText = SimpleDateFormat("d", Locale.US).format(Date(now)),
                        color = textColor(),
                        fontSize = 37.sp,
                        bold = true,
                    )
                }
                Column {
                    IosNumberText(
                        rawText = timeText(now),
                        color = textColor(),
                        fontSize = 19.sp,
                        bold = true,
                    )
                    Spacer(Modifier.height(3.dp))
                    IosNumberText(
                        rawText = SimpleDateFormat("yyyy", Locale.US).format(Date(now)),
                        color = if (dark) Color(0x99EBEBF5) else Color(0x993C3C43),
                        fontSize = 12.sp,
                        bold = false,
                    )
                }
            }
        }
        if (Prefs.showLabels) {
            Spacer(Modifier.height(5.dp))
            BasicText(
                tr("Calendar", "التقويم"),
                maxLines = 1,
                style = TextStyle(
                    color = labelColor,
                    fontSize = Prefs.labelSize.sp,
                    fontWeight = FontWeight.Medium,
                    shadow = if (labelColor == Color.White) Shadow(Color(0x80000000), Offset(0f, 1f), 3.5f) else null
                )
            )
        }
    }
}

@Composable
fun BatteryWidget(size: Dp, labelColor: Color) {
    Column(Modifier.width(size), horizontalAlignment = Alignment.CenterHorizontally) {
        Glass(Modifier.size(size), RoundedCornerShape(24.dp)) {
            val lvl = SystemState.battery
            val col = when {
                SystemState.charging -> IosGreen
                SystemState.powerSave -> BatteryYellow
                lvl <= 20 -> BatteryRed
                else -> IosGreen
            }
            val track = if (isDark()) Color(0x30FFFFFF) else Color(0x20000000)
            val ringSize = (size * 0.54f).coerceIn(64.dp, 92.dp)
            Column(
                Modifier.fillMaxSize().padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(Modifier.size(ringSize), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize()) {
                        val sw = 8.5.dp.toPx()
                        drawArc(track, 0f, 360f, false, Offset(sw / 2, sw / 2), this.size.copy(this.size.width - sw, this.size.height - sw), style = Stroke(sw))
                        drawArc(col, -90f, 360f * lvl / 100f, false, Offset(sw / 2, sw / 2), this.size.copy(this.size.width - sw, this.size.height - sw), style = Stroke(sw, cap = StrokeCap.Round))
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (SystemState.charging) BoltIcon(textColor())
                        IosNumberText(
                            rawText = "$lvl%",
                            color = textColor(),
                            fontSize = 18.sp,
                            bold = true,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Txt(if (SystemState.charging) tr("Charging", "جارٍ الشحن") else tr("HMD Skyline", "البطارية"), 12f, subTextColor(), maxLines = 1)
            }
        }
        if (Prefs.showLabels) {
            Spacer(Modifier.height(5.dp))
            BasicText(
                tr("Battery", "البطارية"),
                maxLines = 1,
                style = TextStyle(
                    color = labelColor,
                    fontSize = Prefs.labelSize.sp,
                    fontWeight = FontWeight.Medium,
                    shadow = if (labelColor == Color.White) Shadow(Color(0x80000000), Offset(0f, 1f), 3.5f) else null
                )
            )
        }
    }
}

// ------------------------------------------------------------------ iOS Home Page Grid
@Composable
fun HomePage(
    apps: List<AppItem>,
    withWidgets: Boolean,
    editing: Boolean,
    selected: String?,
    labelColor: Color,
    returnedKey: String,
    returnScale: Float,
    onTap: (AppItem, Rect) -> Unit,
    onLong: (AppItem, Rect) -> Unit,
    onRemove: (AppItem) -> Unit,
) {
    val cols = Prefs.columns.coerceIn(3, 6)
    val totalRows = Prefs.rows.coerceIn(4, 8)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sideMargin = Prefs.gridSideMargin.dp
        val topPad = Prefs.gridTopPadding.dp
        val innerW = (maxWidth - sideMargin * 2).coerceAtLeast(180.dp)
        val availH = (maxHeight - topPad - 4.dp).coerceAtLeast(240.dp)

        // Ensure at least 16dp horizontal gap even on 5–6 columns
        val minColGap = 16.dp
        val maxHorizontalIcon = ((innerW - minColGap * (cols - 1)) / cols).coerceAtLeast(40.dp)
        val labelBlock = if (Prefs.showLabels) (5.dp + (Prefs.labelSize + 6f).dp) else 0.dp

        var rowGap = Prefs.gridRowGap.dp
        var iconDp = minOf(Prefs.iconSize.dp, maxHorizontalIcon)

        // Fit all configured rows comfortably without clipping into the Search pill
        val neededForNatural = (iconDp + labelBlock) * totalRows + rowGap * (totalRows - 1)
        if (neededForNatural > availH) {
            val minGap = 8.dp
            val maxFitGap = ((availH - (iconDp + labelBlock) * totalRows) / (totalRows - 1).coerceAtLeast(1)).coerceAtLeast(minGap)
            rowGap = minOf(rowGap, maxFitGap)
            val stillNeeded = (iconDp + labelBlock) * totalRows + rowGap * (totalRows - 1)
            if (stillNeeded > availH) {
                iconDp = (((availH - rowGap * (totalRows - 1)) / totalRows) - labelBlock).coerceIn(38.dp, iconDp)
            }
        }

        val colGap = if (cols > 1) ((innerW - iconDp * cols) / (cols - 1)).coerceAtLeast(8.dp) else 16.dp
        val maxLabelW = iconDp + colGap - 4.dp

        // Two-row span available for 2x2 square widgets (+ widget label)
        val twoRowsBudget = (iconDp + labelBlock) * 2 + rowGap
        val widgetGap = 16.dp
        val idealSquare = (innerW - widgetGap) / 2
        val widgetCardSize = minOf(idealSquare, (twoRowsBudget - labelBlock).coerceAtLeast(96.dp))

        Column(
            Modifier.fillMaxSize().padding(top = topPad, start = sideMargin, end = sideMargin),
            verticalArrangement = Arrangement.spacedBy(rowGap)
        ) {
            if (withWidgets && (Prefs.clockWidget || Prefs.batteryWidget)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = if (Prefs.clockWidget && Prefs.batteryWidget) Arrangement.SpaceBetween else Arrangement.Start
                ) {
                    if (Prefs.clockWidget) ClockWidget(widgetCardSize, labelColor)
                    if (Prefs.batteryWidget) BatteryWidget(widgetCardSize, labelColor)
                }
            }

            val iconRows = apps.chunked(cols)
            iconRows.forEachIndexed { r, row ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    for (c in 0 until cols) {
                        val app = row.getOrNull(c)
                        if (app != null) {
                            AppIcon(
                                app = app,
                                labelColor = labelColor,
                                editing = editing,
                                selected = selected == app.key,
                                index = r * cols + c,
                                iconSize = iconDp,
                                maxLabelWidth = maxLabelW,
                                returnBounce = if (app.key == returnedKey) returnScale else 1f,
                                onRemove = { onRemove(app) },
                                onLong = { onLong(app, it) },
                                onClick = if (editing) ({ onTap(app, it) }) else null,
                            )
                        } else {
                            Spacer(Modifier.width(iconDp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Dock(
    apps: List<AppItem>,
    editing: Boolean,
    selected: String?,
    returnedKey: String = "",
    returnScale: Float = 1f,
    onTap: (AppItem, Rect) -> Unit,
    onLong: (AppItem, Rect) -> Unit,
    onRemove: (AppItem) -> Unit,
) {
    val cfg = LocalConfiguration.current
    val outerPad = 14.dp
    // Align inner padding with gridSideMargin so 4 dock icons sit right under the 4 grid columns
    val innerPad = (Prefs.gridSideMargin.dp - outerPad).coerceIn(14.dp, 26.dp)
    val availW = cfg.screenWidthDp.dp - outerPad * 2 - innerPad * 2
    val count = apps.size.coerceAtLeast(1)
    val maxDockIcon = ((availW - 14.dp * (count - 1).coerceAtLeast(0)) / count).coerceAtLeast(44.dp)
    val dockIcon = minOf(Prefs.iconSize.dp, maxDockIcon)

    Glass(
        Modifier.padding(horizontal = outerPad).fillMaxWidth().height(dockIcon + 30.dp),
        RoundedCornerShape(36.dp),
        elevation = 8f
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = innerPad),
            horizontalArrangement = if (apps.size >= 4) Arrangement.SpaceBetween
            else Arrangement.spacedBy(26.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            apps.forEachIndexed { i, a ->
                AppIcon(
                    a,
                    showLabel = false,
                    editing = editing,
                    selected = selected == a.key,
                    index = i + 3,
                    iconSize = dockIcon,
                    returnBounce = if (a.key == returnedKey) returnScale else 1f,
                    onRemove = { onRemove(a) },
                    onLong = { onLong(a, it) },
                    onClick = if (editing) ({ onTap(a, it) }) else null
                )
            }
        }
    }
}

@Composable
fun PageDots(count: Int, current: Int, onSearch: () -> Unit) {
    if (Prefs.searchPill) {
        Glass(
            Modifier.wrapContentWidth().height(30.dp).pressable(onClick = onSearch),
            CircleShape,
            elevation = 3f
        ) {
            Row(
                Modifier.fillMaxHeight().padding(horizontal = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SearchGlyph(Color.White.copy(alpha = 0.92f), 11.5.dp)
                Spacer(Modifier.width(5.dp))
                Txt(tr("Search", "بحث"), 12f, Color.White.copy(alpha = 0.92f), FontWeight.Medium)
            }
        }
    } else if (count > 1) {
        Glass(Modifier.wrapContentWidth().height(22.dp), CircleShape, elevation = 2f) {
            Row(
                Modifier.fillMaxHeight().padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(count) { i ->
                    Box(
                        Modifier.size(7.dp).clip(CircleShape)
                            .background(if (i == current) Color.White else Color.White.copy(alpha = 0.35f))
                    )
                }
            }
        }
    }
}

@Composable
fun SearchGlyph(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val sw = size.toPx() * 0.14f
    val r = this.size.width * 0.34f
    drawCircle(color, r, Offset(r + sw / 2, r + sw / 2), style = Stroke(sw))
    drawLine(color, Offset(r * 1.75f + sw / 2, r * 1.75f + sw / 2), Offset(this.size.width - sw / 2, this.size.height - sw / 2), sw, StrokeCap.Round)
}

/** iOS-style spring long-press menu, unfolding from the icon over a blurred home screen. */
@Composable
fun ContextMenu(
    app: AppItem,
    anchor: Rect,
    screenH: Float,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onSettings: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val inDock = app.key in Prefs.dockApps
    val pop = remember { Animatable(0f) }
    LaunchedEffect(app.key) {
        pop.animateTo(1f, spring(dampingRatio = 0.74f, stiffness = 460f))
    }

    val items = buildList {
        add(tr("Edit Home Screen", "تعديل الشاشة الرئيسية") to onEdit)
        add(tr("Launcher Settings", "إعدادات اللانشر") to onSettings)
        add((if (inDock) tr("Remove from Dock", "إزالة من الشريط") else tr("Add to Dock", "إضافة إلى الشريط")) to {
            if (inDock) { Prefs.dockApps = Prefs.dockApps - app.key; Prefs.homeApps = Prefs.homeApps + app.key }
            else {
                val d = Prefs.dockApps
                if (d.size >= Prefs.dockCount) { Prefs.homeApps = Prefs.homeApps.map { if (it == app.key) d.last() else it }; Prefs.dockApps = d.dropLast(1) + app.key }
                else { Prefs.dockApps = d + app.key; Prefs.homeApps = Prefs.homeApps - app.key }
            }
            onDismiss()
        })
        add(tr("Remove from Home", "إزالة من الرئيسية") to {
            Prefs.homeApps = Prefs.homeApps - app.key; Prefs.dockApps = Prefs.dockApps - app.key
            Prefs.removedApps = Prefs.removedApps + app.key; onDismiss()
        })
        add(tr("Hide App", "إخفاء التطبيق") to {
            Prefs.hiddenApps = Prefs.hiddenApps + app.key
            Prefs.homeApps = Prefs.homeApps - app.key; Prefs.dockApps = Prefs.dockApps - app.key; onDismiss()
        })
        add(tr("App Info", "معلومات التطبيق") to { Apps.appInfo(ctx, app); onDismiss() })
        add(tr("Uninstall", "إلغاء التثبيت") to { Apps.uninstall(ctx, app); onDismiss() })
    }
    val d = LocalDensity.current
    val screenWDp = LocalConfiguration.current.screenWidthDp.dp
    val menuH = with(d) { (items.size * 46).dp.toPx() }
    val below = anchor.bottom + menuH + 40 < screenH
    val menuX = (with(d) { anchor.left.toDp() } - 10.dp).coerceIn(14.dp, screenWDp - 264.dp)
    val originX = ((with(d) { anchor.center.x.toDp() } - menuX) / 250.dp).coerceIn(0.1f, 0.9f)
    val originY = if (below) 0f else 1f

    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f * pop.value)).pressable(onClick = onDismiss)) {
        val iconScale = 1f + 0.08f * pop.value
        Box(
            Modifier.offset(with(d) { anchor.left.toDp() }, with(d) { anchor.top.toDp() })
                .graphicsLayer { scaleX = iconScale; scaleY = iconScale; shadowElevation = 18f * pop.value }
        ) {
            IconImage(app, with(d) { anchor.width.toDp() })
        }
        Glass(
            Modifier.offset(
                x = menuX,
                y = with(d) { (if (below) anchor.bottom + 14f else anchor.top - menuH - 14f).toDp() }
            ).width(250.dp)
                .graphicsLayer {
                    val s = 0.72f + 0.28f * pop.value
                    scaleX = s; scaleY = s
                    alpha = pop.value.coerceIn(0f, 1f)
                    transformOrigin = TransformOrigin(originX, originY)
                },
            RoundedCornerShape(22.dp),
            tint = Prefs.glassTint + 0.24f
        ) {
            Column {
                items.forEachIndexed { i, (label, act) ->
                    Box(Modifier.fillMaxWidth().height(46.dp).pressable(onClick = act).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                        Txt(label, 15.5f, if (i == items.lastIndex) Color(0xFFFF453A) else textColor())
                    }
                    if (i < items.lastIndex) Box(Modifier.fillMaxWidth().height(0.5.dp).background(subTextColor().copy(alpha = 0.28f)))
                }
            }
        }
    }
}
