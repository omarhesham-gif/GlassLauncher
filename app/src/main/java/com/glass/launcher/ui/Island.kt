package com.glass.launcher.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.glass.launcher.core.Flash
import com.glass.launcher.core.Prefs
import com.glass.launcher.core.SystemState
import com.glass.launcher.core.tr
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class Mode { HIDDEN, IDLE, MEDIA, CHARGING, NOTIF, BIG_MEDIA, BIG_INFO }

/**
 * Dynamic Island. Sits around the punch-hole camera, morphs with springs between
 * idle → media → charging → notification → expanded states.
 * [onTarget] reports the size it is going to, so an overlay window can resize itself.
 */
@Composable
fun DynamicIsland(onTarget: (Dp, Dp) -> Unit = { _, _ -> }, onLongPress: () -> Unit = {}) {
    val view = LocalView.current
    val screenW = LocalConfiguration.current.screenWidthDp.dp
    var expanded by remember { mutableStateOf(false) }
    var showFlash by remember { mutableStateOf<Flash?>(null) }
    val flash = SystemState.flash
    val media = SystemState.media?.takeIf { Prefs.islandMedia }

    LaunchedEffect(flash) {
        val f = flash ?: return@LaunchedEffect
        val allowed = when (f.kind) {
            Flash.NOTIF -> Prefs.islandNotifs
            Flash.CHARGING -> Prefs.islandCharging
            else -> false
        }
        if (allowed && System.currentTimeMillis() - f.stamp < 3000) {
            showFlash = f; haptic(view)
            delay((if (f.kind == Flash.CHARGING) 3000f else Prefs.islandDuration * 1000f).toLong())
            showFlash = null
        }
    }
    LaunchedEffect(expanded) { if (expanded) { delay(7000); expanded = false } }

    val mode = when {
        expanded && media != null -> Mode.BIG_MEDIA
        expanded -> Mode.BIG_INFO
        showFlash?.kind == Flash.NOTIF -> Mode.NOTIF
        showFlash?.kind == Flash.CHARGING -> Mode.CHARGING
        media != null && media.playing -> Mode.MEDIA
        Prefs.islandIdle -> Mode.IDLE
        else -> Mode.HIDDEN
    }
    val bw = Prefs.islandWidth.dp
    val bh = Prefs.islandHeight.dp
    val wide = minOf(screenW - 22.dp, 400.dp)
    val (tw, th) = when (mode) {
        Mode.HIDDEN -> bh to bh
        Mode.IDLE -> bw to bh
        Mode.MEDIA -> bw + 84.dp to bh
        Mode.CHARGING -> bw + 150.dp to bh
        Mode.NOTIF -> wide to 72.dp
        Mode.BIG_MEDIA -> wide to 176.dp
        Mode.BIG_INFO -> wide to 84.dp
    }
    LaunchedEffect(tw, th) { onTarget(tw, th) }
    val sp = spring<Dp>(dampingRatio = 0.72f, stiffness = 380f)
    val w by animateDpAsState(tw, sp, label = "w")
    val h by animateDpAsState(th, sp, label = "h")
    val a by animateFloatAsState(if (mode == Mode.HIDDEN) 0f else 1f, tween(250), label = "a")
    val radius = minOf(h / 2, 40.dp)

    Box(
        Modifier.size(w, h).alpha(a).clip(RoundedCornerShape(radius)).background(Color.Black)
            .pointerInput(media != null) {
                detectTapGestures(
                    onTap = { haptic(view); expanded = !expanded },
                    onLongPress = { haptic(view, true); onLongPress() }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = mode,
            transitionSpec = { (fadeIn(tween(220, 90)) + scaleIn(tween(260, 60), 0.92f)) togetherWith fadeOut(tween(90)) },
            label = "island"
        ) { m ->
            when (m) {
                Mode.MEDIA -> media?.let { CompactMedia(it.art, it.playing) }
                Mode.CHARGING -> CompactCharging()
                Mode.NOTIF -> showFlash?.let { NotifContent(it) }
                Mode.BIG_MEDIA -> media?.let { BigMedia(it) }
                Mode.BIG_INFO -> BigInfo()
                else -> Box(Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun CompactMedia(art: Bitmap?, playing: Boolean) = Row(
    Modifier.fillMaxSize().padding(horizontal = 7.dp), verticalAlignment = Alignment.CenterVertically
) {
    Art(art, 23.dp, 7.dp)
    Spacer(Modifier.weight(1f))
    Waveform(artColor(art), playing)
    Spacer(Modifier.width(5.dp))
}

@Composable
private fun CompactCharging() = Row(
    Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically
) {
    Txt(tr("Charging", "جارٍ الشحن"), 14f, Color.White, FontWeight.Medium)
    Spacer(Modifier.weight(1f))
    Txt("${SystemState.battery}%", 14f, IosGreen, FontWeight.SemiBold)
    Spacer(Modifier.width(6.dp))
    BatteryIcon(SystemState.battery, true, Color.White, false)
}

@Composable
private fun NotifContent(f: Flash) {
    val icon = remember(f) { runCatching { f.icon?.toBitmap(96, 96)?.asImageBitmap() }.getOrNull() }
    Row(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Image(icon, null, Modifier.size(42.dp).clip(Squircle))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Txt(f.title, 15f, Color.White, FontWeight.SemiBold, maxLines = 1)
            Txt(f.text, 13.5f, Color(0xCCFFFFFF), maxLines = 1)
        }
        Txt(tr("now", "الآن"), 12f, Color(0x99FFFFFF))
    }
}

@Composable
private fun BigInfo() {
    val now = rememberNow()
    Row(Modifier.fillMaxSize().padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Txt(timeText(now), 30f, Color.White, FontWeight.SemiBold)
            Txt(SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(Date(now)), 13f, Color(0xAAFFFFFF))
        }
        Column(horizontalAlignment = Alignment.End) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt("${SystemState.battery}%", 20f, if (SystemState.charging) IosGreen else Color.White, FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                BatteryIcon(SystemState.battery, SystemState.charging, Color.White, false)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (SystemState.wifiOn) WifiIcon(SystemState.wifiLevel, Color(0xAAFFFFFF))
                CellIcon(SystemState.cellLevel, Color(0xAAFFFFFF))
            }
        }
    }
}

@Composable
private fun BigMedia(m: com.glass.launcher.core.MediaInfo) {
    val view = LocalView.current
    val tc = m.controller?.transportControls
    val progress by produceState(0f, m) {
        while (true) {
            val st = m.controller?.playbackState
            val dur = m.controller?.metadata?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) ?: 0L
            if (st != null && dur > 0) {
                val pos = st.position + if (st.state == android.media.session.PlaybackState.STATE_PLAYING)
                    ((android.os.SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong() else 0L
                value = (pos.toFloat() / dur).coerceIn(0f, 1f)
            }
            delay(500)
        }
    }
    Column(Modifier.fillMaxSize().padding(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Art(m.art, 54.dp, 12.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Txt(m.title, 16f, Color.White, FontWeight.SemiBold, maxLines = 1)
                Txt(m.artist, 14f, Color(0x99FFFFFF), maxLines = 1)
            }
            Waveform(artColor(m.art), m.playing)
        }
        Spacer(Modifier.height(14.dp))
        Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(Color(0x33FFFFFF))) {
            Box(Modifier.fillMaxWidth(progress).height(5.dp).clip(CircleShape).background(Color.White))
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            MediaBtn(0) { haptic(view); tc?.skipToPrevious() }
            MediaBtn(if (m.playing) 1 else 2) { haptic(view); if (m.playing) tc?.pause() else tc?.play() }
            MediaBtn(3) { haptic(view); tc?.skipToNext() }
        }
    }
}

/** 0 previous, 1 pause, 2 play, 3 next – drawn like SF Symbols. */
@Composable
private fun MediaBtn(kind: Int, onClick: () -> Unit) = Box(
    Modifier.size(44.dp).pressable(onClick = onClick), contentAlignment = Alignment.Center
) {
    Canvas(Modifier.size(if (kind == 1 || kind == 2) 26.dp else 30.dp, 22.dp)) {
        val w = size.width; val hh = size.height
        fun tri(x: Float, tw: Float, right: Boolean) = drawPath(Path().apply {
            if (right) { moveTo(x, 0f); lineTo(x + tw, hh / 2); lineTo(x, hh) } else { moveTo(x + tw, 0f); lineTo(x, hh / 2); lineTo(x + tw, hh) }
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
private fun artColor(art: Bitmap?): Color = remember(art) {
    art?.let { runCatching { Color(Bitmap.createScaledBitmap(it, 1, 1, true).getPixel(0, 0)).let { c ->
        if (c.red + c.green + c.blue < 0.6f) Color.White else c } }.getOrNull() } ?: IosGreen
}

@Composable
private fun Waveform(color: Color, playing: Boolean) {
    val t = rememberInfiniteTransition(label = "wave")
    val bars = (0 until 5).map { i ->
        t.animateFloat(0.25f, 1f, infiniteRepeatable(tween(380 + i * 90), RepeatMode.Reverse), label = "b$i")
    }
    Canvas(Modifier.size(22.dp, 16.dp)) {
        val bw = size.width / 9f
        bars.forEachIndexed { i, v ->
            val hh = size.height * (if (playing) v.value else 0.2f)
            drawRoundRect(color, Offset(i * bw * 2, (size.height - hh) / 2), Size(bw, hh), CornerRadius(bw / 2))
        }
    }
}
