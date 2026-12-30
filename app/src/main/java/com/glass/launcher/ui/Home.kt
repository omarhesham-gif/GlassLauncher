package com.glass.launcher.ui

import android.app.ActivityOptions
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.text.BasicText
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
    val darkBg = Brush.verticalGradient(listOf(Color(0xFF3A3A3C), Color(0xFF111112)))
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
    else Box(Modifier.size(size).graphicsLayer { this.shape = shape; clip = true; shadowElevation = 6f }) { content() }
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
    Column(
        Modifier.width(iconSize + 22.dp).graphicsLayer { rotationZ = wiggle },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.onGloballyPositioned { bounds = it.boundsInRoot() }
                .pressable(onLongClick = onLong?.let { { it(bounds) } }) {
                    if (onClick != null) onClick(bounds) else {
                        val opts = ActivityOptions.makeScaleUpAnimation(
                            view, bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt()
                        ).toBundle()
                        Apps.launch(ctx, app, opts)
                    }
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
                app.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = labelColor, fontSize = Prefs.labelSize.sp, textAlign = TextAlign.Center,
                    shadow = if (labelColor == Color.White) Shadow(Color(0x66000000), Offset(0f, 1f), 4f) else null
                )
            )
        }
    }
}

// ------------------------------------------------------------------ widgets
@Composable
fun ClockWidget(modifier: Modifier) = Glass(modifier, RoundedCornerShape(26.dp)) {
    val now = rememberNow()
    val dark = isDark()
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Txt(SimpleDateFormat("EEEE", Locale.getDefault()).format(Date(now)).uppercase(), 12f, Color(0xFFFF453A), FontWeight.SemiBold)
        Txt(SimpleDateFormat("d", Locale.getDefault()).format(Date(now)), 44f, textColor(), FontWeight.Light)
        Column {
            Txt(timeText(now), 22f, textColor(), FontWeight.SemiBold)
            Txt(SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(Date(now)), 12f, if (dark) Color(0x99FFFFFF) else Color(0x99000000))
        }
    }
}

@Composable
fun BatteryWidget(modifier: Modifier) = Glass(modifier, RoundedCornerShape(26.dp)) {
    val lvl = SystemState.battery
    val col = when { SystemState.charging -> IosGreen; SystemState.powerSave -> BatteryYellow; lvl <= 20 -> BatteryRed; else -> IosGreen }
    val track = if (isDark()) Color(0x33FFFFFF) else Color(0x22000000)
    Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val sw = 9.dp.toPx()
                drawArc(track, 0f, 360f, false, Offset(sw / 2, sw / 2), size.copy(size.width - sw, size.height - sw), style = Stroke(sw))
                drawArc(col, -90f, 360f * lvl / 100f, false, Offset(sw / 2, sw / 2), size.copy(size.width - sw, size.height - sw), style = Stroke(sw, cap = StrokeCap.Round))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (SystemState.charging) BoltIcon(textColor())
                Txt("$lvl%", 19f, textColor(), FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(8.dp))
        Txt(if (SystemState.charging) tr("Charging", "يشحن") else tr("Battery", "البطارية"), 13f, subTextColor())
    }
}

// ------------------------------------------------------------------ home page grid
@Composable
fun HomePage(
    apps: List<AppItem>, withWidgets: Boolean, editing: Boolean, selected: String?,
    cellH: Dp, onTap: (AppItem, Rect) -> Unit, onLong: (AppItem, Rect) -> Unit, onRemove: (AppItem) -> Unit,
) {
    val cols = Prefs.columns
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        if (withWidgets) {
            Row(Modifier.fillMaxWidth().height(cellH * 2).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (Prefs.clockWidget) ClockWidget(Modifier.weight(1f).fillMaxSize())
                if (Prefs.batteryWidget) BatteryWidget(Modifier.weight(1f).fillMaxSize())
            }
        }
        apps.chunked(cols).forEachIndexed { r, row ->
            Row(Modifier.fillMaxWidth().height(cellH)) {
                row.forEachIndexed { c, app ->
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        AppIcon(
                            app, editing = editing, selected = selected == app.key, index = r * cols + c,
                            onRemove = { onRemove(app) },
                            onLong = { onLong(app, it) },
                            onClick = if (editing) ({ onTap(app, it) }) else null,
                        )
                    }
                }
                repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
fun Dock(apps: List<AppItem>, editing: Boolean, selected: String?, onTap: (AppItem, Rect) -> Unit, onLong: (AppItem, Rect) -> Unit, onRemove: (AppItem) -> Unit) {
    Glass(
        Modifier.padding(horizontal = 12.dp).fillMaxWidth().height(Prefs.iconSize.dp + 30.dp),
        RoundedCornerShape(34.dp)
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            apps.forEachIndexed { i, a ->
                AppIcon(
                    a, showLabel = false, editing = editing, selected = selected == a.key, index = i + 3,
                    onRemove = { onRemove(a) }, onLong = { onLong(a, it) },
                    onClick = if (editing) ({ onTap(a, it) }) else null
                )
            }
        }
    }
}

@Composable
fun PageDots(count: Int, current: Int, onSearch: () -> Unit) {
    if (Prefs.searchPill) {
        Glass(Modifier.height(30.dp).pressable(onClick = onSearch), CircleShape, elevation = 4f) {
            Row(Modifier.padding(horizontal = 14.dp).fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                SearchGlyph(textColor(), 13.dp)
                Spacer(Modifier.width(6.dp))
                Txt(tr("Search", "بحث"), 13f, textColor(), FontWeight.Medium)
            }
        }
    } else if (count > 1) {
        Glass(Modifier.height(22.dp), CircleShape, elevation = 2f) {
            Row(Modifier.padding(horizontal = 10.dp).fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                repeat(count) { i ->
                    Box(Modifier.size(7.dp).clip(CircleShape).background(if (i == current) textColor() else textColor().copy(alpha = 0.35f)))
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

/** iOS-style long-press menu, rendered on glass over a blurred home screen. */
@Composable
fun ContextMenu(app: AppItem, anchor: Rect, screenH: Float, onDismiss: () -> Unit, onEdit: () -> Unit) {
    val ctx = LocalContext.current
    val inDock = app.key in Prefs.dockApps
    val items = buildList {
        add(tr("Edit Home Screen", "تعديل الشاشة الرئيسية") to onEdit)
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
    val d = androidx.compose.ui.platform.LocalDensity.current
    val menuH = with(d) { (items.size * 46).dp.toPx() }
    val below = anchor.bottom + menuH + 40 < screenH
    Box(Modifier.fillMaxSize().background(Color(0x33000000)).pressable(onClick = onDismiss)) {
        val x = with(d) { anchor.left.toDp() }
        Box(Modifier.offset(with(d) { anchor.left.toDp() }, with(d) { anchor.top.toDp() })) { IconImage(app, with(d) { anchor.width.toDp() }) }
        Glass(
            Modifier.offset(
                x = (x - 10.dp).coerceIn(12.dp, with(d) { (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp) } - 262.dp),
                y = with(d) { (if (below) anchor.bottom + 16f else anchor.top - menuH - 16f).toDp() }
            ).width(250.dp),
            RoundedCornerShape(22.dp), tint = Prefs.glassTint + 0.25f
        ) {
            Column {
                items.forEachIndexed { i, (label, act) ->
                    Box(Modifier.fillMaxWidth().height(46.dp).pressable(onClick = act).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                        Txt(label, 15.5f, if (i == items.lastIndex) Color(0xFFFF453A) else textColor())
                    }
                    if (i < items.lastIndex) Box(Modifier.fillMaxWidth().height(0.5.dp).background(subTextColor().copy(alpha = 0.3f)))
                }
            }
        }
    }
}
