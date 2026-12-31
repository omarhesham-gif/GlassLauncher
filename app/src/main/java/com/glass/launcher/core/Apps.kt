package com.glass.launcher.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppItem(
    val key: String,              // "package/activity"
    val pkg: String,
    val label: String,
    val fg: ImageBitmap,          // foreground layer (or full legacy icon)
    val bg: ImageBitmap?,         // background layer, null for legacy icons
    val category: Int,
    val installed: Long,
    val component: ComponentName,
    val user: UserHandle,
)

object Apps {
    val all = mutableStateListOf<AppItem>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var la: LauncherApps
    private const val ICON_PX = 192

    fun byKey(key: String) = all.firstOrNull { it.key == key }

    fun start(ctx: Context) {
        val c = ctx.applicationContext
        if (::la.isInitialized) return
        la = c.getSystemService(LauncherApps::class.java)
        reload(c)
        la.registerCallback(object : LauncherApps.Callback() {
            override fun onPackageRemoved(p: String, u: UserHandle) = reload(c)
            override fun onPackageAdded(p: String, u: UserHandle) = reload(c)
            override fun onPackageChanged(p: String, u: UserHandle) = reload(c)
            override fun onPackagesAvailable(p: Array<out String>, u: UserHandle, r: Boolean) = reload(c)
            override fun onPackagesUnavailable(p: Array<out String>, u: UserHandle, r: Boolean) = reload(c)
        })
    }

    fun reload(c: Context) {
        scope.launch {
            val list = withContext(Dispatchers.Default) {
                la.profiles.flatMap { u -> la.getActivityList(null, u) }
                    .filter { it.componentName.packageName != c.packageName }
                    .map { toItem(c, it) }
                    .sortedBy { it.label.lowercase() }
            }
            all.clear(); all.addAll(list)
            syncLayout(c)
        }
    }

    private fun toItem(c: Context, i: LauncherActivityInfo): AppItem {
        val d = runCatching { i.getIcon(0) }.getOrNull()
            ?: c.packageManager.defaultActivityIcon
        val (fg, bg) = renderIcon(d)
        val pkgInfo = runCatching { c.packageManager.getPackageInfo(i.componentName.packageName, 0) }.getOrNull()
        return AppItem(
            key = i.componentName.flattenToShortString(),
            pkg = i.componentName.packageName,
            label = i.label.toString(),
            fg = fg, bg = bg,
            category = i.applicationInfo.category,
            installed = pkgInfo?.firstInstallTime ?: 0L,
            component = i.componentName,
            user = i.user,
        )
    }

    /** Adaptive icons are rendered full-bleed so we can clip them to any shape (squircle, circle …). */
    private fun renderIcon(d: Drawable): Pair<ImageBitmap, ImageBitmap?> {
        fun draw(dr: Drawable?, full: Boolean): Bitmap {
            val b = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
            if (dr == null) return b
            val cv = Canvas(b)
            if (full) {
                val o = ICON_PX / 4
                dr.setBounds(-o, -o, ICON_PX + o, ICON_PX + o)
            } else dr.setBounds(0, 0, ICON_PX, ICON_PX)
            dr.draw(cv)
            return b
        }
        return if (d is AdaptiveIconDrawable) {
            draw(d.foreground, true).asImageBitmap() to draw(d.background, true).asImageBitmap()
        } else draw(d, false).asImageBitmap() to null
    }

    /** Keeps home/dock lists consistent with installed apps. New apps are appended to the home screen. */
    private fun syncLayout(c: Context) {
        val keys = all.map { it.key }.toSet()
        if (!Prefs.initialized) {
            Prefs.dockApps = defaultDock(c).filter { it in keys }.distinct().take(Prefs.dockCount)
            Prefs.homeApps = all.map { it.key }.filter { it !in Prefs.dockApps }
            Prefs.initialized = true
            return
        }
        val known = Prefs.homeApps.toSet() + Prefs.dockApps + Prefs.hiddenApps + Prefs.removedFromHome()
        val fresh = all.map { it.key }.filter { it !in known }
        Prefs.homeApps = Prefs.homeApps.filter { it in keys } + fresh
        Prefs.dockApps = Prefs.dockApps.filter { it in keys }
    }

    private fun defaultDock(c: Context): List<String> {
        val pm = c.packageManager
        val intents = listOf(
            Intent(Intent.ACTION_DIAL),
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")),
            Intent("android.media.action.STILL_IMAGE_CAMERA"),
        )
        return intents.mapNotNull { intent ->
            val pkg = pm.resolveActivity(intent, 0)?.activityInfo?.packageName ?: return@mapNotNull null
            all.firstOrNull { it.pkg == pkg }?.key
        }
    }

    fun launch(
        c: Context,
        a: AppItem,
        view: android.view.View? = null,
        bounds: androidx.compose.ui.geometry.Rect? = null,
    ) {
        Prefs.bumpLaunch(a.key)
        var sourceRect: android.graphics.Rect? = null
        var opts: android.os.Bundle? = null
        if (view != null && bounds != null && !bounds.isEmpty) {
            SystemState.onAppLaunching(a, bounds)
            val loc = IntArray(2)
            view.getLocationOnScreen(loc)
            val l = loc[0] + bounds.left.toInt()
            val t = loc[1] + bounds.top.toInt()
            val w = bounds.width.toInt().coerceAtLeast(1)
            val h = bounds.height.toInt().coerceAtLeast(1)
            sourceRect = android.graphics.Rect(l, t, l + w, t + h)
            opts = if (Prefs.iosAnimations) {
                android.app.ActivityOptions.makeClipRevealAnimation(
                    view, bounds.left.toInt(), bounds.top.toInt(), w, h
                ).toBundle()
            } else {
                android.app.ActivityOptions.makeScaleUpAnimation(
                    view, bounds.left.toInt(), bounds.top.toInt(), w, h
                ).toBundle()
            }
        } else {
            SystemState.lastLaunchedKey = a.key
        }
        runCatching { la.startMainActivity(a.component, a.user, sourceRect, opts) }
    }

    fun appInfo(c: Context, a: AppItem) = runCatching {
        la.startAppDetailsActivity(a.component, a.user, null, null)
    }

    fun uninstall(c: Context, a: AppItem) = runCatching {
        c.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${a.pkg}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun categoryName(cat: Int): String = when (cat) {
        ApplicationInfo.CATEGORY_SOCIAL -> tr("Social", "التواصل")
        ApplicationInfo.CATEGORY_PRODUCTIVITY -> tr("Productivity", "الإنتاجية")
        ApplicationInfo.CATEGORY_GAME -> tr("Games", "الألعاب")
        ApplicationInfo.CATEGORY_AUDIO -> tr("Music & Audio", "الموسيقى والصوت")
        ApplicationInfo.CATEGORY_VIDEO -> tr("Entertainment", "الترفيه")
        ApplicationInfo.CATEGORY_IMAGE -> tr("Photo & Video", "الصور والفيديو")
        ApplicationInfo.CATEGORY_NEWS -> tr("News & Reading", "الأخبار والقراءة")
        ApplicationInfo.CATEGORY_MAPS -> tr("Travel & Maps", "السفر والخرائط")
        else -> tr("Utilities", "أدوات")
    }

    fun openSettingsScreen(c: Context, action: String) = runCatching {
        c.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess || runCatching {
        c.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    val myUser: UserHandle get() = Process.myUserHandle()
}
