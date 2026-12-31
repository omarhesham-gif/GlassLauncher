package com.glass.launcher.ui

import android.app.SearchManager
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glass.launcher.core.AppItem
import com.glass.launcher.core.Apps
import com.glass.launcher.core.Prefs
import com.glass.launcher.core.tr

fun visibleApps(): List<AppItem> = Apps.all.filter { it.key !in Prefs.hiddenApps }

@Composable
fun SearchField(
    value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier,
    focus: FocusRequester? = null, onGo: () -> Unit = {}
) {
    Glass(modifier.fillMaxWidth().height(44.dp), CircleShape, elevation = 6f) {
        Row(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            SearchGlyph(subTextColor(), 15.dp)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Txt(hint, 16f, subTextColor())
                BasicTextField(
                    value, onChange, singleLine = true,
                    textStyle = TextStyle(color = textColor(), fontSize = 16.sp),
                    cursorBrush = SolidColor(Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { onGo() }),
                    modifier = Modifier.fillMaxWidth().let { if (focus != null) it.focusRequester(focus) else it }
                )
            }
            if (value.isNotEmpty()) Box(
                Modifier.size(18.dp).background(subTextColor(), CircleShape).pressable { onChange("") },
                contentAlignment = Alignment.Center
            ) { Txt("✕", 10f, if (isDark()) Color.Black else Color.White, FontWeight.Bold) }
        }
    }
}

private fun search(q: String): List<AppItem> {
    val s = q.trim().lowercase()
    if (s.isEmpty()) return emptyList()
    return visibleApps().filter { it.label.lowercase().contains(s) || it.pkg.contains(s) }
        .sortedBy { if (it.label.lowercase().startsWith(s)) 0 else 1 }
}

fun suggestions(n: Int): List<AppItem> {
    val byCount = Prefs.launchCounts.mapNotNull { Apps.byKey(it.substringBefore('=')) }.filter { it.key !in Prefs.hiddenApps }
    return (byCount + visibleApps()).distinct().take(n)
}

// ------------------------------------------------------------------ App Library
@Composable
fun AppLibrary() {
    var query by remember { mutableStateOf("") }
    var open by remember { mutableStateOf<Pair<String, List<AppItem>>?>(null) }
    var lastOpen by remember { mutableStateOf<Pair<String, List<AppItem>>?>(null) }
    if (open != null) lastOpen = open

    val apps = visibleApps()
    val groups = remember(apps.size, Prefs.launchCounts) {
        buildList {
            add(tr("Suggestions", "اقتراحات") to suggestions(8))
            add(tr("Recently Added", "أضيفت مؤخرًا") to apps.sortedByDescending { it.installed }.take(8))
            apps.groupBy { Apps.categoryName(it.category) }.toSortedMap().forEach { (k, v) -> add(k to v) }
        }.filter { it.second.isNotEmpty() }
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = Prefs.gridSideMargin.dp.coerceIn(16.dp, 26.dp))) {
            Spacer(Modifier.height(Prefs.gridTopPadding.dp + 8.dp))
            SearchField(query, { query = it }, tr("App Library", "مكتبة التطبيقات"))
            Spacer(Modifier.height(18.dp))
            if (query.isNotBlank()) {
                Glass(Modifier.fillMaxWidth().weight(1f).padding(bottom = 16.dp), RoundedCornerShape(26.dp)) {
                    LazyColumn(Modifier.fillMaxSize().padding(8.dp)) {
                        items(search(query), key = { it.key }) { a -> AppRow(a) }
                    }
                }
            } else {
                BoxWithConstraints(Modifier.weight(1f)) {
                    val gap = 18.dp
                    val tile = (maxWidth - gap) / 2
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(gap)) {
                        items(groups.chunked(2)) { pair ->
                            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                                pair.forEach { (name, list) -> Folder(name, list, tile) { open = name to list } }
                            }
                        }
                        item { Spacer(Modifier.height(24.dp)) }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = open != null,
            enter = fadeIn(tween(180)) + scaleIn(spring(dampingRatio = 0.76f, stiffness = 420f), initialScale = 0.80f),
            exit = fadeOut(tween(150)) + scaleOut(tween(150), targetScale = 0.85f)
        ) {
            val (name, list) = lastOpen ?: return@AnimatedVisibility
            Box(Modifier.fillMaxSize().background(Color(0x55000000)).pressable { open = null }, contentAlignment = Alignment.Center) {
                Glass(Modifier.padding(22.dp).fillMaxWidth(), RoundedCornerShape(36.dp), tint = Prefs.glassTint + 0.16f) {
                    Column(Modifier.padding(20.dp)) {
                        Txt(name, 24f, textColor(), FontWeight.Bold)
                        Spacer(Modifier.height(16.dp))
                        list.chunked(4).take(6).forEach { row ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                for (c in 0 until 4) {
                                    val a = row.getOrNull(c)
                                    if (a != null) AppIcon(a, labelColor = textColor(), iconSize = 56.dp)
                                    else Spacer(Modifier.width(56.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Folder(name: String, list: List<AppItem>, size: Dp, onOpen: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Glass(Modifier.size(size), RoundedCornerShape(28.dp)) {
            val cell = (size - 38.dp) / 2
            Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (r in 0..1) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (c in 0..1) {
                        val i = r * 2 + c
                        if (i == 3 && list.size > 4) {
                            Box(Modifier.size(cell).pressable(onClick = onOpen)) {
                                Column(Modifier.fillMaxSize().padding(2.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    list.drop(3).take(4).chunked(2).forEach { row ->
                                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                            row.forEach { IconImage(it, (cell - 9.dp) / 2) }
                                        }
                                    }
                                }
                            }
                        } else list.getOrNull(i)?.let { a ->
                            var b by remember { mutableStateOf(Rect.Zero) }
                            Box(
                                Modifier.size(cell)
                                    .onGloballyPositioned { b = it.boundsInRoot() }
                                    .pressable { Apps.launch(ctx, a, view, b) }
                            ) { IconImage(a, cell) }
                        } ?: Spacer(Modifier.size(cell))
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Txt(name, 12f, Color.White, FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun AppRow(a: AppItem) {
    val ctx = LocalContext.current
    val view = LocalView.current
    var b by remember { mutableStateOf(Rect.Zero) }
    Row(
        Modifier.fillMaxWidth().height(56.dp)
            .pressable { Apps.launch(ctx, a, view, b) }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.onGloballyPositioned { b = it.boundsInRoot() }) {
            IconImage(a, 42.dp)
        }
        Spacer(Modifier.width(14.dp))
        Txt(a.label, 16f, textColor(), maxLines = 1)
    }
}

// ------------------------------------------------------------------ Spotlight
@Composable
fun Spotlight(onClose: () -> Unit, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    var q by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val kb = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus(); kb?.show() } }
    val results = search(q)
    fun go(i: Intent) { runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }; onClose() }

    Box(Modifier.fillMaxSize().background(Color(0x44000000)).pressable { kb?.hide(); onClose() }) {
        Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 18.dp)) {
            Spacer(Modifier.height(38.dp))
            SearchField(
                q, { q = it }, tr("Search", "بحث"), focus = focus,
                onGo = { results.firstOrNull()?.let { Apps.launch(ctx, it, view, null); onClose() } }
            )
            Spacer(Modifier.height(16.dp))
            val list = if (q.isBlank()) suggestions(8) else results.take(8)
            if (list.isNotEmpty()) Glass(Modifier.fillMaxWidth(), RoundedCornerShape(26.dp)) {
                Column(Modifier.padding(vertical = 14.dp, horizontal = 16.dp)) {
                    Txt(
                        if (q.isBlank()) tr("Siri Suggestions", "اقتراحات") else tr("Applications", "التطبيقات"),
                        13f, subTextColor(), FontWeight.SemiBold, Modifier.padding(bottom = 10.dp)
                    )
                    list.chunked(4).forEach { row ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            for (c in 0 until 4) {
                                val a = row.getOrNull(c)
                                if (a != null) {
                                    AppIcon(
                                        a, labelColor = textColor(), iconSize = 56.dp,
                                        onClick = { rect -> kb?.hide(); Apps.launch(ctx, a, view, rect); onClose() }
                                    )
                                } else Spacer(Modifier.width(56.dp))
                            }
                        }
                    }
                }
            }
            if (q.isNotBlank()) {
                Spacer(Modifier.height(14.dp))
                Glass(Modifier.fillMaxWidth(), RoundedCornerShape(22.dp)) {
                    Column {
                        ActionRow(tr("Search the web for “$q”", "ابحث في الويب عن “$q”")) {
                            go(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q))
                        }
                        ActionRow(tr("Search in Play Store", "ابحث في متجر Play")) {
                            go(Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=" + Uri.encode(q))))
                        }
                        ActionRow(tr("Launcher Settings", "إعدادات اللانشر")) { onClose(); onOpenSettings() }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionRow(label: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().height(50.dp).pressable(onClick = onClick).padding(horizontal = 16.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    SearchGlyph(Accent, 15.dp)
    Spacer(Modifier.width(12.dp))
    Txt(label, 15.5f, textColor(), maxLines = 1)
}
