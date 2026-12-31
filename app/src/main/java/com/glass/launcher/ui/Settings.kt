package com.glass.launcher.ui

import android.app.role.RoleManager
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.glass.launcher.core.Apps
import com.glass.launcher.core.Flash
import com.glass.launcher.core.Prefs
import com.glass.launcher.core.SystemState
import com.glass.launcher.core.Wallpaper
import com.glass.launcher.core.tr
import kotlinx.coroutines.launch

private val iosColors = listOf(
    0xFF0A84FF, 0xFF5E5CE6, 0xFFBF5AF2, 0xFFFF375F, 0xFFFF453A, 0xFFFF9F0A, 0xFFFFD60A, 0xFF30D158, 0xFF64D2FF, 0xFF8E8E93
).map { it.toInt() }

@Composable
fun SettingsScreen(onClose: () -> Unit) {
    var page by remember { mutableIntStateOf(0) }
    BackHandler {
        if (page == 10) page = 6
        else if (page != 0) page = 0
        else onClose()
    }
    val dark = isDark()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val dir = if (rtl) -1 else 1
    val titles = listOf(
        tr("Settings", "الإعدادات"),
        tr("Setup & Permissions", "الإعداد والأذونات"),
        tr("Wallpaper & Theme", "الخلفية والمظهر"),
        tr("Liquid Glass", "الزجاج السائل"),
        tr("Home Screen & Icons", "الشاشة الرئيسية والأيقونات"),
        tr("Dock & App Library", "الشريط ومكتبة التطبيقات"),
        tr("Status Bar", "شريط الحالة"),
        tr("Dynamic Island", "الجزيرة الديناميكية"),
        tr("Navigation Bar", "شريط التنقل"),
        tr("Hidden Apps", "التطبيقات المخفية"),
        tr("Game Apps", "تطبيقات الألعاب"),
    )
    Box(Modifier.fillMaxSize().background(if (dark) Color.Black else Color(0xFFF2F2F7))) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.pressable {
                        if (page == 10) page = 6
                        else if (page != 0) page = 0
                        else onClose()
                    }.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Canvas(Modifier.size(10.dp, 18.dp)) {
                        val sw = 2.6.dp.toPx()
                        if (rtl) {
                            drawLine(Accent, Offset(0f, 0f), Offset(size.width, size.height / 2), sw, StrokeCap.Round)
                            drawLine(Accent, Offset(size.width, size.height / 2), Offset(0f, size.height), sw, StrokeCap.Round)
                        } else {
                            drawLine(Accent, Offset(size.width, 0f), Offset(0f, size.height / 2), sw, StrokeCap.Round)
                            drawLine(Accent, Offset(0f, size.height / 2), Offset(size.width, size.height), sw, StrokeCap.Round)
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    Txt(
                        when (page) {
                            0 -> tr("Home", "الرئيسية")
                            10 -> titles[6]
                            else -> titles[0]
                        },
                        17f,
                        Accent
                    )
                }
            }

            // Authentic iOS directional push/pop navigation transition with parallax
            AnimatedContent(
                targetState = page,
                transitionSpec = {
                    val pushing = targetState > initialState
                    if (pushing) {
                        (slideInHorizontally(spring(dampingRatio = 0.88f, stiffness = 380f)) { it * dir } + fadeIn(tween(150))) togetherWith
                            (slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { (-it / 3) * dir } + fadeOut(tween(220)))
                    } else {
                        (slideInHorizontally(spring(dampingRatio = 0.88f, stiffness = 380f)) { (-it / 3) * dir } + fadeIn(tween(150))) togetherWith
                            (slideOutHorizontally(tween(240, easing = FastOutSlowInEasing)) { it * dir } + fadeOut(tween(180)))
                    }
                },
                label = "settingsNav"
            ) { p ->
                Column(
                    Modifier.fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                ) {
                    Txt(titles[p], 32f, textColor(), FontWeight.Bold, Modifier.padding(start = 4.dp, bottom = 12.dp))
                    when (p) {
                        0 -> RootPage { page = it }
                        1 -> SetupPage()
                        2 -> WallpaperPage()
                        3 -> GlassPage()
                        4 -> IconsPage()
                        5 -> DockPage()
                        6 -> StatusPage(onPickGames = { page = 10 })
                        7 -> IslandPage()
                        8 -> NavPage()
                        9 -> HiddenPage()
                        10 -> GamesPickerPage()
                    }
                    Spacer(Modifier.height(80.dp))
                }
            }
        }
    }
}

// ------------------------------------------------------------------ building blocks
@Composable
private fun Section(title: String? = null, footer: String? = null, content: @Composable () -> Unit) {
    if (title != null) Txt(title.uppercase(), 12.5f, subTextColor(), modifier = Modifier.padding(start = 16.dp, top = 18.dp, bottom = 6.dp))
    else Spacer(Modifier.height(18.dp))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (isDark()) Color(0xFF1C1C1E) else Color.White)) { content() }
    if (footer != null) Txt(footer, 12.5f, subTextColor(), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp))
}

@Composable private fun Divider() = Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(subTextColor().copy(alpha = 0.25f)))

@Composable
private fun RowSwitch(label: String, v: Boolean, last: Boolean = false, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(label, 16f, modifier = Modifier.weight(1f)); IosSwitch(v, set)
    }
    if (!last) Divider()
}

@Composable
private fun RowSlider(label: String, v: Float, range: ClosedFloatingPointRange<Float>, fmt: (Float) -> String = { "%.0f".format(it) }, last: Boolean = false, set: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row { Txt(label, 15f, modifier = Modifier.weight(1f)); Txt(fmt(v), 15f, subTextColor()) }
        IosSlider(v, range, set)
    }
    if (!last) Divider()
}

@Composable
private fun RowSeg(label: String?, opts: List<String>, sel: Int, last: Boolean = false, set: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        if (label != null) { Txt(label, 15f); Spacer(Modifier.height(8.dp)) }
        Segmented(opts, sel, set)
    }
    if (!last) Divider()
}

@Composable
private fun RowNav(label: String, color: Color, value: String = "", last: Boolean = false, onClick: () -> Unit) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(Modifier.fillMaxWidth().height(50.dp).pressable(onClick = onClick).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(color))
        Spacer(Modifier.width(14.dp))
        Txt(label, 16f, modifier = Modifier.weight(1f))
        Txt(value, 15f, subTextColor())
        Spacer(Modifier.width(8.dp))
        Txt(if (rtl) "‹" else "›", 22f, subTextColor())
    }
    if (!last) Box(Modifier.padding(start = 60.dp).fillMaxWidth().height(0.5.dp).background(subTextColor().copy(alpha = 0.25f)))
}

@Composable
private fun WallpaperStrip(height: Int = 150, content: @Composable BoxScope.() -> Unit) {
    Spacer(Modifier.height(8.dp))
    Box(Modifier.fillMaxWidth().height(height.dp).clip(RoundedCornerShape(22.dp))) {
        Wallpaper.sharp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        content()
    }
}

// ------------------------------------------------------------------ pages
@Composable
private fun RootPage(go: (Int) -> Unit) {
    val ctx = LocalContext.current
    val ready = SystemState.overlayRunning && NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
    Section {
        RowNav(titles(1), Color(0xFF8E8E93), if (ready) "✓" else tr("Needed", "مطلوب"), last = true) { go(1) }
    }
    Section {
        RowNav(titles(2), Color(0xFF0A84FF)) { go(2) }
        RowNav(titles(3), Color(0xFF64D2FF)) { go(3) }
        RowNav(titles(4), Color(0xFF5E5CE6)) { go(4) }
        RowNav(titles(5), Color(0xFF30D158), last = true) { go(5) }
    }
    Section {
        RowNav(titles(6), Color(0xFFFF9F0A)) { go(6) }
        RowNav(titles(7), Color(0xFF1C1C1E)) { go(7) }
        RowNav(titles(8), Color(0xFFFF375F), last = true) { go(8) }
    }
    Section(footer = "Glass Launcher 2.0 · HMD Skyline") {
        RowNav(titles(9), Color(0xFF636366), "${Prefs.hiddenApps.size}") { go(9) }
        RowSwitch(tr("iOS Launch & Nav Animations", "أنميشن iOS في الفتح والتنقل"), Prefs.iosAnimations) { Prefs.iosAnimations = it }
        RowSwitch(tr("Haptic feedback", "الاهتزاز عند اللمس"), Prefs.haptics) { Prefs.haptics = it }
        RowNav(tr("Reset Home Screen layout", "إعادة ترتيب الشاشة الرئيسية"), Color(0xFFFF453A), last = true) {
            Prefs.initialized = false; Prefs.removedApps = emptyList(); Apps.reload(ctx)
        }
    }
}

private fun titles(i: Int) = listOf(
    "", tr("Setup & Permissions", "الإعداد والأذونات"), tr("Wallpaper & Theme", "الخلفية والمظهر"), tr("Liquid Glass", "الزجاج السائل"),
    tr("Home Screen & Icons", "الشاشة الرئيسية والأيقونات"), tr("Dock & App Library", "الشريط ومكتبة التطبيقات"), tr("Status Bar", "شريط الحالة"),
    tr("Dynamic Island", "الجزيرة الديناميكية"), tr("Navigation Bar", "شريط التنقل"), tr("Hidden Apps", "التطبيقات المخفية")
)[i]

@Composable
private fun SetupPage() {
    val ctx = LocalContext.current
    val rm = ctx.getSystemService(RoleManager::class.java)
    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    val isHome = rm.isRoleHeld(RoleManager.ROLE_HOME)
    val notif = NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
    fun open(a: String) = runCatching { ctx.startActivity(Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    Section(footer = tr("Make Glass the Home app so the Home button and gestures return here.", "اجعل Glass التطبيق الرئيسي حتى يرجعك زر/إيماءة الرئيسية إليه.")) {
        Step(tr("Default Home app", "التطبيق الرئيسي الافتراضي"), isHome) { roleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_HOME)) }
    }
    Section(footer = tr(
        "Required for the Dynamic Island, the transparent status bar over apps and the gesture navigation bar. On Android 14, if the switch is greyed out: App info → ⋮ → Allow restricted settings.",
        "مطلوب للجزيرة الديناميكية وشريط الحالة الشفاف فوق التطبيقات وشريط التنقل. في أندرويد 14 لو الزر رمادي: معلومات التطبيق ← ⋮ ← السماح بالإعدادات المقيدة."
    )) {
        Step(tr("Accessibility service", "خدمة إمكانية الوصول"), SystemState.overlayRunning) { open(Settings.ACTION_ACCESSIBILITY_SETTINGS) }
        Divider()
        Step(tr("Allow restricted settings (App info)", "السماح بالإعدادات المقيدة (معلومات التطبيق)"), null) {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
    Section(footer = tr("Lets the island show music and notifications.", "يسمح للجزيرة بعرض الموسيقى والإشعارات.")) {
        Step(tr("Notification access", "الوصول إلى الإشعارات"), notif) { open(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }
    }
    Section(footer = tr(
        "Tip: choose Gesture navigation in Android Settings → System → Gestures, so Glass’s bar replaces the 3 buttons.",
        "نصيحة: اختار التنقل بالإيماءات من إعدادات أندرويد ← النظام ← الإيماءات، علشان شريط Glass يحل محل الأزرار الثلاثة."
    )) {
        Step(tr("System navigation settings", "إعدادات التنقل في النظام"), null) { if (open("android.settings.GESTURE_SETTINGS").isFailure) open(Settings.ACTION_SETTINGS) }
    }
}

@Composable
private fun Step(label: String, done: Boolean?, onClick: () -> Unit) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(Modifier.fillMaxWidth().height(52.dp).pressable(onClick = onClick).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(label, 16f, modifier = Modifier.weight(1f))
        when (done) {
            true -> Txt("✓ " + tr("On", "مفعّل"), 15f, IosGreen, FontWeight.SemiBold)
            false -> Txt(tr("Turn On", "تفعيل"), 15f, Accent, FontWeight.SemiBold)
            null -> Txt(if (rtl) "‹" else "›", 22f, subTextColor())
        }
    }
}

@Composable
private fun WallpaperPage() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { Wallpaper.setCustom(ctx, uri) }
    }
    val previews = remember { (0 until Wallpaper.count).map { Wallpaper.preview(it) } }
    Section(tr("Wallpaper", "الخلفية")) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                Modifier.size(70.dp, 140.dp).clip(RoundedCornerShape(14.dp)).background(if (isDark()) Color(0xFF2C2C2E) else Color(0xFFE5E5EA))
                    .then(if (Prefs.wallpaper == -1) Modifier.border(3.dp, Accent, RoundedCornerShape(14.dp)) else Modifier)
                    .pressable { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                contentAlignment = Alignment.Center
            ) { Txt("＋\n" + tr("Photo", "صورة"), 13f, Accent, FontWeight.SemiBold) }
            previews.forEachIndexed { i, img ->
                Image(img, null, Modifier.size(70.dp, 140.dp).clip(RoundedCornerShape(14.dp))
                    .then(if (Prefs.wallpaper == i) Modifier.border(3.dp, Accent, RoundedCornerShape(14.dp)) else Modifier)
                    .pressable { Prefs.wallpaper = i }, contentScale = ContentScale.Crop)
            }
        }
        Divider()
        RowSlider(tr("Dim wallpaper", "تعتيم الخلفية"), Prefs.wallpaperDim, 0f..0.6f, { "${(it * 100).toInt()}%" }, last = true) { Prefs.wallpaperDim = it }
    }
    Section(tr("Appearance", "المظهر")) {
        RowSeg(null, listOf(tr("Auto", "تلقائي"), tr("Light", "فاتح"), tr("Dark", "داكن")), Prefs.themeMode, last = true) { Prefs.themeMode = it }
    }
    Section(tr("Accent colour", "لون التمييز")) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            iosColors.forEach { c ->
                Box(Modifier.size(34.dp).clip(CircleShape).background(Color(c))
                    .then(if (Prefs.accent == c) Modifier.border(3.dp, textColor(), CircleShape) else Modifier)
                    .pressable { Prefs.accent = c })
            }
        }
    }
}

@Composable
private fun GlassPage() {
    WallpaperStrip(170) {
        Glass(Modifier.align(Alignment.Center).size(220.dp, 100.dp), RoundedCornerShape(30.dp)) {
            Txt("Liquid Glass", 20f, textColor(), FontWeight.SemiBold, Modifier.align(Alignment.Center))
        }
    }
    Section(footer = tr("Blur and saturation are applied after you leave the slider.", "التمويه والتشبع يتطبقوا بعد ما تسيب المؤشر.")) {
        RowSlider(tr("Blur", "التمويه"), Prefs.glassBlur, 0f..60f) { Prefs.glassBlur = it }
        RowSlider(tr("Tint", "التلوين"), Prefs.glassTint, 0f..0.6f, { "${(it * 100).toInt()}%" }) { Prefs.glassTint = it }
        RowSlider(tr("Edge highlight", "لمعة الحواف"), Prefs.glassHighlight, 0f..1f, { "${(it * 100).toInt()}%" }) { Prefs.glassHighlight = it }
        RowSlider(tr("Colour saturation", "تشبع الألوان"), Prefs.glassSaturation, 0.5f..2f, { "%.2f×".format(it) }, last = true) { Prefs.glassSaturation = it }
    }
}

@Composable
private fun IconsPage() {
    val sample = visibleApps().take(4)
    WallpaperStrip(130) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = Prefs.gridSideMargin.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            sample.forEach { AppIcon(it, iconSize = Prefs.iconSize.dp.coerceAtMost(64.dp), onClick = {}) }
        }
    }
    Section {
        Row(
            Modifier.fillMaxWidth().height(50.dp).pressable { Prefs.applyIphoneSpacingPreset() }.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Txt(tr("Apply Exact iPhone Pro Spacing", "تطبيق مسافات وتخطيط الآيفون تلقائيًا"), 15.5f, Accent, FontWeight.SemiBold)
        }
    }
    Section(tr("Icon", "الأيقونة")) {
        RowSeg(tr("Shape", "الشكل"), listOf(tr("Squircle", "iOS"), tr("Circle", "دائرة"), tr("Rounded", "مستدير"), tr("Drop", "قطرة"), tr("Square", "مربع")), Prefs.iconShape) { Prefs.iconShape = it }
        RowSeg(tr("Style", "النمط"), listOf(tr("Default", "افتراضي"), tr("Dark", "داكن"), tr("Tinted", "ملوّن"), tr("Clear", "شفاف")), Prefs.iconStyle) { Prefs.iconStyle = it }
        RowSlider(tr("Icon size", "حجم الأيقونة"), Prefs.iconSize, 46f..72f, { "${it.toInt()} dp" }) { Prefs.iconSize = it }
        RowSwitch(tr("Show labels", "إظهار الأسماء"), Prefs.showLabels) { Prefs.showLabels = it }
        RowSlider(tr("Label size", "حجم الاسم"), Prefs.labelSize, 9f..15f, { "%.1f".format(it) }, last = true) { Prefs.labelSize = it }
    }
    Section(tr("Grid & Spacing", "الشبكة والمسافات")) {
        RowSlider(tr("Columns", "الأعمدة"), Prefs.columns.toFloat(), 3f..6f) { Prefs.columns = it.toInt() }
        RowSlider(tr("Rows", "الصفوف"), Prefs.rows.toFloat(), 4f..8f) { Prefs.rows = it.toInt() }
        RowSlider(tr("Screen side margin", "هامش الشاشة الجانبي"), Prefs.gridSideMargin, 14f..40f, { "${it.toInt()} dp" }) { Prefs.gridSideMargin = it }
        RowSlider(tr("Top space below Island", "المسافة تحت الجزيرة"), Prefs.gridTopPadding, 6f..36f, { "${it.toInt()} dp" }) { Prefs.gridTopPadding = it }
        RowSlider(tr("Vertical row gap", "المسافة الرأسية بين الصفوف"), Prefs.gridRowGap, 6f..28f, { "${it.toInt()} dp" }, last = true) { Prefs.gridRowGap = it }
    }
    Section(tr("Animations & Widgets", "الحركة والأدوات")) {
        RowSwitch(tr("iOS SpringBoard animations", "أنميشن iOS عند فتح التطبيقات"), Prefs.iosAnimations) { Prefs.iosAnimations = it }
        RowSlider(tr("Animation speed", "سرعة الأنميشن"), Prefs.animSpeed, 0.7f..1.5f, { "%.2f×".format(it) }) { Prefs.animSpeed = it }
        RowSwitch(tr("Calendar & clock widget", "أداة التقويم والساعة"), Prefs.clockWidget) { Prefs.clockWidget = it }
        RowSwitch(tr("Battery widget", "أداة البطارية"), Prefs.batteryWidget, last = true) { Prefs.batteryWidget = it }
    }
}

@Composable
private fun DockPage() {
    Section(tr("Dock", "الشريط")) {
        RowSwitch(tr("Show Dock", "إظهار الشريط"), Prefs.dockEnabled) { Prefs.dockEnabled = it }
        RowSlider(tr("Apps in Dock", "عدد تطبيقات الشريط"), Prefs.dockCount.toFloat(), 3f..5f) {
            Prefs.dockCount = it.toInt()
            if (Prefs.dockApps.size > Prefs.dockCount) {
                Prefs.homeApps = Prefs.homeApps + Prefs.dockApps.drop(Prefs.dockCount)
                Prefs.dockApps = Prefs.dockApps.take(Prefs.dockCount)
            }
        }
        RowSlider(tr("Bottom margin", "المسافة من أسفل الشاشة"), Prefs.dockBottomMargin, 4f..32f, { "${it.toInt()} dp" }, last = true) {
            Prefs.dockBottomMargin = it
        }
    }
    Section(tr("Pages", "الصفحات"), tr("Swipe down on the Home Screen to open Spotlight search.", "اسحب لتحت في الشاشة الرئيسية لفتح بحث Spotlight.")) {
        RowSwitch(tr("Compact Search pill (instead of dots)", "كبسولة البحث (بدل النقاط)"), Prefs.searchPill) { Prefs.searchPill = it }
        RowSwitch(tr("App Library (last page)", "مكتبة التطبيقات (آخر صفحة)"), Prefs.appLibrary, last = true) { Prefs.appLibrary = it }
    }
}

@Composable
private fun StatusPage(onPickGames: () -> Unit) {
    val ctx = LocalContext.current
    val gameCount = remember(Apps.all.size, Prefs.gamePackages) {
        Apps.all.count { SystemState.isGamePackage(ctx, it.pkg) }
    }
    WallpaperStrip(64) { StatusBar(if (SystemState.wallpaperDarkTop) Color.White else Color.Black, height = 52f) }
    Section(
        tr("Status bar", "شريط الحالة"),
        tr(
            "Transparent mode draws crisp iOS icons with zero background everywhere in the system and apps, and automatically hides when you launch a game or fullscreen video.",
            "الوضع الشفاف يعرض أيقونات iOS بدون أي خلفية في النظام وكل التطبيقات، ويختفي تلقائيًا أول ما تفتح أي لعبة أو فيديو بملء الشاشة."
        )
    ) {
        RowSwitch(tr("iOS status bar on Home", "شريط iOS في الرئيسية"), Prefs.sbEnabled) { Prefs.sbEnabled = it }
        RowSwitch(tr("Show everywhere in system & apps", "إظهاره في النظام وكل التطبيقات"), Prefs.sbOverlayApps) { Prefs.sbOverlayApps = it }
        RowSeg(
            tr("Background above apps", "الخلفية فوق التطبيقات"),
            listOf(tr("Transparent", "شفاف تماماً"), tr("Black", "أسود"), tr("Glass", "زجاج")),
            Prefs.sbOverlayBg
        ) { Prefs.sbOverlayBg = it }
        RowSeg(
            tr("Icon colour", "لون الأيقونات"),
            listOf(tr("Auto", "تلقائي"), tr("White", "أبيض"), tr("Dark", "داكن")),
            Prefs.sbColorMode,
            last = true
        ) { Prefs.sbColorMode = it }
    }
    Section(tr("Games & Fullscreen", "الألعاب وملء الشاشة")) {
        RowSwitch(tr("Auto-hide in Games", "إخفاء تلقائي عند تشغيل لعبة"), Prefs.sbHideInGames) { Prefs.sbHideInGames = it }
        RowSwitch(tr("Auto-hide in Fullscreen", "إخفاء في وضع ملء الشاشة"), Prefs.sbHideFullscreen) { Prefs.sbHideFullscreen = it }
        RowNav(tr("Detected Game apps", "تحديد تطبيقات الألعاب"), Color(0xFF5E5CE6), "$gameCount", last = true, onClick = onPickGames)
    }
    Section(tr("Icons", "الأيقونات")) {
        RowSwitch(tr("Cellular signal", "إشارة الشبكة"), Prefs.sbCell) { Prefs.sbCell = it }
        RowSwitch("Wi-Fi", Prefs.sbWifi) { Prefs.sbWifi = it }
        RowSwitch(tr("Battery", "البطارية"), Prefs.sbBattery) { Prefs.sbBattery = it }
        RowSeg(tr("Battery percentage", "نسبة البطارية"), listOf(tr("Hidden", "مخفية"), tr("Inside", "داخل"), tr("Beside", "بجانب")), Prefs.sbPercent) { Prefs.sbPercent = it }
        RowSwitch(tr("Silent / Focus icon", "أيقونة الصامت / التركيز"), Prefs.sbSilent, last = true) { Prefs.sbSilent = it }
    }
    Section(tr("Clock & layout", "الساعة والتخطيط")) {
        RowSwitch(tr("Bold time", "ساعة عريضة"), Prefs.sbBoldTime) { Prefs.sbBoldTime = it }
        RowSwitch(tr("24-hour time", "نظام 24 ساعة"), Prefs.sb24h) { Prefs.sb24h = it }
        RowSlider(tr("Size", "الحجم"), Prefs.sbScale, 0.8f..1.3f, { "%.2f×".format(it) }) { Prefs.sbScale = it }
        RowSlider(tr("Side padding", "الهامش الجانبي"), Prefs.sbSidePadding, 0f..50f, { "${it.toInt()} dp" }, last = true) { Prefs.sbSidePadding = it }
    }
}

@Composable
private fun GamesPickerPage() {
    val ctx = LocalContext.current
    val apps = remember(Apps.all.size) { Apps.all.distinctBy { it.pkg } }
    Section(
        footer = tr(
            "Games are detected automatically. Toggle any app here to force-hide or keep the status bar when that app is open.",
            "يتم التعرف على الألعاب تلقائيًا. يمكنك تفعيل أو إيقاف أي تطبيق هنا لإخفاء شريط الحالة عند فتحه."
        )
    ) {
        apps.forEachIndexed { i, a ->
            val isGame = SystemState.isGamePackage(ctx, a.pkg)
            Row(
                Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconImage(a, 36.dp)
                Spacer(Modifier.width(12.dp))
                Txt(a.label, 15.5f, modifier = Modifier.weight(1f), maxLines = 1)
                IosSwitch(isGame) { checked ->
                    val clean = Prefs.gamePackages.filterNot { it == a.pkg || it == "!${a.pkg}" }
                    Prefs.gamePackages = clean + if (checked) a.pkg else "!${a.pkg}"
                    SystemState.invalidateGameCache()
                }
            }
            if (i < apps.lastIndex) Divider()
        }
    }
}

@Composable
private fun IslandPage() {
    WallpaperStrip(96) {
        Box(Modifier.fillMaxSize().padding(top = 14.dp), contentAlignment = Alignment.TopCenter) {
            DynamicIsland()
        }
    }
    Section(
        footer = tr(
            "Tap or swipe down on the island to open quick controls (Flashlight, Silent, Live Timer, Music). Automatically stays locked onto the physical camera hole in both Portrait and Landscape.",
            "اضغط على الجزيرة أو اسحبها لأسفل لفتح التحكم السريع (الكشاف، الصامت، المؤقت الحي، والموسيقى). تظل مثبتة على موقع الكاميرا الفعلي في الوضعين الرأسي والأفقي."
        )
    ) {
        RowSwitch(tr("Dynamic Island", "الجزيرة الديناميكية"), Prefs.islandEnabled) { Prefs.islandEnabled = it }
        RowSwitch(tr("Show when idle", "إظهارها في وضع الخمول"), Prefs.islandIdle) { Prefs.islandIdle = it }
        RowSwitch(tr("Lock onto camera (Portrait & Landscape)", "تثبيت على الكاميرا (رأسي وأفقي)"), Prefs.islandAutoCutout) { Prefs.islandAutoCutout = it }
        RowSwitch(tr("Hide in Games", "إخفاء في الألعاب"), Prefs.islandHideInGames, last = true) { Prefs.islandHideInGames = it }
    }
    Section(tr("Size & position", "الحجم والمكان")) {
        RowSlider(tr("Width", "العرض"), Prefs.islandWidth, 60f..200f, { "${it.toInt()} dp" }) { Prefs.islandWidth = it }
        RowSlider(tr("Height", "الارتفاع"), Prefs.islandHeight, 24f..48f, { "${it.toInt()} dp" }) { Prefs.islandHeight = it }
        RowSlider(tr("Horizontal offset", "إزاحة أفقية"), Prefs.islandX, -60f..60f, { "${it.toInt()} dp" }) { Prefs.islandX = it }
        RowSlider(tr("Vertical offset", "إزاحة رأسية"), Prefs.islandY, -20f..40f, { "${it.toInt()} dp" }, last = true) { Prefs.islandY = it }
    }
    Section(tr("Live Activities", "الأنشطة التفاعلية")) {
        RowSwitch(tr("Now playing & seek bar", "مشغّل الموسيقى وشريط التقديم"), Prefs.islandMedia) { Prefs.islandMedia = it }
        RowSwitch(tr("Charging", "الشحن"), Prefs.islandCharging) { Prefs.islandCharging = it }
        RowSwitch(tr("Silent / Ring / Focus switch", "تنبيه الصامت والرنين والتركيز"), Prefs.islandRinger) { Prefs.islandRinger = it }
        RowSwitch(tr("Headphones connected", "توصيل السماعات"), Prefs.islandHeadset) { Prefs.islandHeadset = it }
        RowSwitch(tr("Notifications", "الإشعارات"), Prefs.islandNotifs) { Prefs.islandNotifs = it }
        RowSlider(tr("Notification duration", "مدة الإشعار"), Prefs.islandDuration, 2f..10f, { "${it.toInt()} s" }, last = true) { Prefs.islandDuration = it }
        Divider()
        Row(
            Modifier.fillMaxWidth().height(50.dp).pressable {
                SystemState.flash = Flash(Flash.NOTIF, "", "Glass Launcher", tr("Interactive Dynamic Island is ready ✨", "الجزيرة الديناميكية التفاعلية جاهزة ✨"), null)
            }.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Txt(tr("Test notification", "تجربة إشعار"), 16f, Accent)
        }
    }
}

@Composable
private fun NavPage() {
    WallpaperStrip(70) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { NavBar({}, !SystemState.wallpaperDarkTop) } }
    Section(footer = tr("Swipe up: Home · Swipe up and hold: Recents · Swipe sideways: Back.", "اسحب لأعلى: الرئيسية · اسحب واثبت لحظة: التطبيقات الأخيرة · اسحب جانبيًا: رجوع.")) {
        RowSwitch(tr("Navigation bar", "شريط التنقل"), Prefs.navEnabled) { Prefs.navEnabled = it }
        RowSeg(tr("Style", "النمط"), listOf(tr("Pill", "شريط"), tr("Glass pill", "شريط زجاجي"), tr("Buttons", "أزرار")), Prefs.navStyle) { Prefs.navStyle = it }
        RowSeg(tr("Colour", "اللون"), listOf(tr("Auto", "تلقائي"), tr("Light", "فاتح"), tr("Dark", "داكن")), Prefs.navColor, last = true) { Prefs.navColor = it }
    }
    Section(tr("Size", "الحجم")) {
        RowSlider(tr("Width", "العرض"), Prefs.navWidth, 60f..260f, { "${it.toInt()} dp" }) { Prefs.navWidth = it }
        RowSlider(tr("Thickness", "السُمك"), Prefs.navThickness, 3f..10f, { "${it.toInt()} dp" }) { Prefs.navThickness = it }
        RowSlider(tr("Opacity", "الشفافية"), Prefs.navOpacity, 0.2f..1f, { "${(it * 100).toInt()}%" }) { Prefs.navOpacity = it }
        RowSlider(tr("Touch area", "مساحة اللمس"), Prefs.navZone, 12f..48f, { "${it.toInt()} dp" }) { Prefs.navZone = it }
        RowSlider(tr("Bottom margin", "المسافة من الأسفل"), Prefs.navBottom, 0f..24f, { "${it.toInt()} dp" }, last = true) { Prefs.navBottom = it }
    }
    Section(tr("Gestures", "الإيماءات")) {
        RowSeg(tr("Swipe sideways", "السحب الجانبي"), listOf(tr("Back", "رجوع"), tr("Last app", "آخر تطبيق"), tr("None", "لا شيء")), Prefs.navSideSwipe) { Prefs.navSideSwipe = it }
        RowSeg(tr("Double tap", "نقرتان"), listOf(tr("None", "لا شيء"), tr("Lock", "قفل"), tr("Notifs", "إشعارات"), tr("Quick", "سريعة")), Prefs.navDoubleTap) { Prefs.navDoubleTap = it }
        RowSeg(tr("Long press", "ضغط مطوّل"), listOf(tr("None", "لا شيء"), tr("Recents", "الأخيرة"), tr("Notifs", "إشعارات"), tr("Power", "الطاقة")), Prefs.navLongPress, last = true) { Prefs.navLongPress = it }
    }
}

@Composable
private fun HiddenPage() {
    val hidden = Prefs.hiddenApps.mapNotNull { Apps.byKey(it) }
    Section(footer = tr("Tap an app to unhide it.", "اضغط على تطبيق لإظهاره.")) {
        if (hidden.isEmpty()) Txt(tr("No hidden apps", "لا توجد تطبيقات مخفية"), 16f, subTextColor(), modifier = Modifier.padding(16.dp))
        hidden.forEachIndexed { i, a ->
            Row(Modifier.fillMaxWidth().height(56.dp).pressable {
                Prefs.hiddenApps = Prefs.hiddenApps - a.key; Prefs.homeApps = Prefs.homeApps + a.key
            }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                IconImage(a, 38.dp); Spacer(Modifier.width(14.dp)); Txt(a.label, 16f, modifier = Modifier.weight(1f))
                Txt(tr("Unhide", "إظهار"), 15f, Accent)
            }
            if (i < hidden.lastIndex) Divider()
        }
    }
}
