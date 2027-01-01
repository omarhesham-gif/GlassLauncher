package com.glass.launcher.service

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.glass.launcher.core.Flash
import com.glass.launcher.core.MediaInfo
import com.glass.launcher.core.SystemState
import kotlin.math.max

/**
 * Feeds the Dynamic Island with now-playing media (all active sessions tracked, art scaled safely)
 * and real heads-up/default+ notifications (deduplicated, avatar-aware, auto-cleared on dismiss).
 */
class GlassNotificationListener : NotificationListenerService() {
    private var msm: MediaSessionManager? = null
    private val tracked = ArrayList<MediaController>(4)
    private var current: MediaController? = null
    private var lastArtRef: Bitmap? = null
    private var cachedSmallArt: Bitmap? = null
    private var cachedAccent: Int = 0xFF34C759.toInt()

    private var lastNotifSig = ""
    private var lastNotifUptime = 0L

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { syncSessions(it) }
    private val cb = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = reevaluateBest()
        override fun onMetadataChanged(metadata: MediaMetadata?) = reevaluateBest()
        override fun onSessionDestroyed() = refreshFromManager()
    }

    override fun onListenerConnected() {
        val cn = ComponentName(this, GlassNotificationListener::class.java)
        msm = getSystemService(MediaSessionManager::class.java)
        runCatching {
            msm?.addOnActiveSessionsChangedListener(sessionsListener, cn)
            syncSessions(msm?.getActiveSessions(cn))
        }
    }

    override fun onListenerDisconnected() {
        runCatching { msm?.removeOnActiveSessionsChangedListener(sessionsListener) }
        clearTracked()
        current = null
        SystemState.media = null
    }

    private fun clearTracked() {
        tracked.forEach { runCatching { it.unregisterCallback(cb) } }
        tracked.clear()
    }

    private fun refreshFromManager() {
        val cn = ComponentName(this, GlassNotificationListener::class.java)
        runCatching { syncSessions(msm?.getActiveSessions(cn)) }
    }

    private fun syncSessions(list: List<MediaController>?) {
        clearTracked()
        list?.take(5)?.forEach { mc ->
            runCatching { mc.registerCallback(cb); tracked.add(mc) }
        }
        reevaluateBest()
    }

    private fun reevaluateBest() {
        val best = tracked.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: current?.takeIf { c -> tracked.any { it.sessionToken == c.sessionToken } }
            ?: tracked.firstOrNull()
        current = best
        publish()
    }

    private fun publish() {
        val c = current ?: run { SystemState.media = null; return }
        val md = runCatching { c.metadata }.getOrNull()
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)?.trim() ?: ""
        if (title.isBlank()) { SystemState.media = null; return }
        val rawArt = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (rawArt !== lastArtRef) {
            lastArtRef = rawArt
            cachedSmallArt = rawArt?.let(::downsampleArt)
            cachedAccent = cachedSmallArt?.let(::extractVibrantColor) ?: 0xFF34C759.toInt()
        }
        val state = runCatching { c.playbackState?.state }.getOrNull()
        SystemState.media = MediaInfo(
            title = title,
            artist = (md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: "").trim(),
            art = cachedSmallArt,
            accentArgb = cachedAccent,
            playing = state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING,
            pkg = c.packageName,
            controller = c
        )
    }

    private fun downsampleArt(src: Bitmap): Bitmap = runCatching {
        val maxDim = max(src.width, src.height)
        if (maxDim <= 220) src
        else {
            val scale = 220f / maxDim
            Bitmap.createScaledBitmap(
                src,
                (src.width * scale).toInt().coerceAtLeast(1),
                (src.height * scale).toInt().coerceAtLeast(1),
                true
            )
        }
    }.getOrDefault(src)

    private fun extractVibrantColor(b: Bitmap): Int = runCatching {
        val tiny = Bitmap.createScaledBitmap(b, 6, 6, true)
        var bestScore = -1f
        var bestColor = 0xFF34C759.toInt()
        for (y in 0 until tiny.height) {
            for (x in 0 until tiny.width) {
                val p = tiny.getPixel(x, y)
                val r = (p shr 16 and 255) / 255f
                val g = (p shr 8 and 255) / 255f
                val bl = (p and 255) / 255f
                val mx = maxOf(r, g, bl)
                val mn = minOf(r, g, bl)
                val sat = if (mx > 0.05f) (mx - mn) / mx else 0f
                val lum = 0.2126f * r + 0.7152f * g + 0.0722f * bl
                val score = sat * 1.4f + lum * 0.5f
                if (lum > 0.22f && score > bestScore) {
                    bestScore = score
                    // Boost slightly if dim so waveform stays vivid on black OLED
                    val boost = if (mx < 0.65f) 0.85f / mx.coerceAtLeast(0.25f) else 1f
                    val rr = ((r * boost).coerceIn(0f, 1f) * 255f).toInt()
                    val gg = ((g * boost).coerceIn(0f, 1f) * 255f).toInt()
                    val bb = ((bl * boost).coerceIn(0f, 1f) * 255f).toInt()
                    bestColor = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                }
            }
        }
        if (tiny !== b) tiny.recycle()
        bestColor
    }.getOrDefault(0xFF34C759.toInt())

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if (sbn.packageName == packageName || sbn.packageName == "android" || sbn.packageName == "com.android.systemui") return
        if (sbn.isOngoing) return
        if (n.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_FOREGROUND_SERVICE) != 0) return
        if (n.category == Notification.CATEGORY_TRANSPORT ||
            n.category == Notification.CATEGORY_PROGRESS ||
            n.category == Notification.CATEGORY_SERVICE ||
            n.category == Notification.CATEGORY_SYSTEM
        ) return

        // Filter out silent / low-importance background updates using Notification Ranking
        runCatching {
            val ranking = Ranking()
            if (currentRanking?.getRanking(sbn.key, ranking) == true) {
                if (ranking.importance < NotificationManager.IMPORTANCE_DEFAULT || ranking.isAmbient) return
            }
        }

        val ex = n.extras ?: return
        val title = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.takeIf { it.isNotBlank() }
            ?: ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
            ?: return
        if (title.isBlank()) return
        val text = (ex.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: ex.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString() ?: "").trim()

        // Deduplicate rapid notification bursts within 2.5s
        val now = SystemClock.uptimeMillis()
        val sig = "${sbn.packageName}|$title|$text"
        if (sig == lastNotifSig && now - lastNotifUptime < 2500L) return
        lastNotifSig = sig
        lastNotifUptime = now

        val appIcon = runCatching { packageManager.getApplicationIcon(sbn.packageName) }.getOrNull()
        val largeAvatar = runCatching { n.getLargeIcon()?.loadDrawable(this) }.getOrNull()

        SystemState.flash = Flash(
            kind = Flash.NOTIF,
            pkg = sbn.packageName,
            title = title,
            text = text,
            icon = largeAvatar ?: appIcon,
            appBadge = if (largeAvatar != null) appIcon else null,
            intent = n.contentIntent,
            notifKey = sbn.key
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        val cur = SystemState.flash ?: return
        if (cur.kind == Flash.NOTIF && cur.notifKey == sbn.key) {
            SystemState.flash = null
        }
    }
}
