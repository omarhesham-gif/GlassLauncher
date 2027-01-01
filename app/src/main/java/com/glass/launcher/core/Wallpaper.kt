package com.glass.launcher.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/** Wallpaper engine: built-in iOS-like mesh gradients or your own photo + a pre-blurred copy for Liquid Glass. */
object Wallpaper {
    var sharp by mutableStateOf<ImageBitmap?>(null)
    var blurred by mutableStateOf<ImageBitmap?>(null)

    private class Blob(val color: Int, val x: Float, val y: Float, val r: Float)
    private class Palette(val base: Int, val blobs: List<Blob>)

    private val palettes = listOf(
        Palette(0xFF0B1E4A.toInt(), listOf(Blob(0xFF3A7BFF.toInt(), .2f, .15f, .7f), Blob(0xFFB04DFF.toInt(), .9f, .45f, .65f), Blob(0xFF00D1C1.toInt(), .3f, .9f, .7f))),
        Palette(0xFF2A0F3D.toInt(), listOf(Blob(0xFFFF5E8A.toInt(), .8f, .1f, .7f), Blob(0xFFFF9F45.toInt(), .1f, .55f, .6f), Blob(0xFF6A3DFF.toInt(), .7f, .95f, .75f))),
        Palette(0xFF04201C.toInt(), listOf(Blob(0xFF1ED39A.toInt(), .15f, .2f, .65f), Blob(0xFF0A84FF.toInt(), .9f, .6f, .7f), Blob(0xFF9BE15D.toInt(), .2f, .95f, .55f))),
        Palette(0xFFF2E9E1.toInt(), listOf(Blob(0xFFFFB199.toInt(), .1f, .1f, .7f), Blob(0xFFA7C5FF.toInt(), .95f, .5f, .7f), Blob(0xFFFFE29A.toInt(), .3f, .95f, .6f))),
        Palette(0xFF000000.toInt(), listOf(Blob(0xFF1C1C3A.toInt(), .5f, .2f, .8f), Blob(0xFF2B0A3D.toInt(), .5f, .9f, .7f))),
        Palette(0xFF101820.toInt(), listOf(Blob(0xFFFF453A.toInt(), .9f, .15f, .6f), Blob(0xFFFF9F0A.toInt(), .1f, .6f, .6f), Blob(0xFF5E5CE6.toInt(), .8f, .95f, .6f))),
        Palette(0xFFDDE9F7.toInt(), listOf(Blob(0xFF64D2FF.toInt(), .2f, .2f, .7f), Blob(0xFFBF5AF2.toInt(), .85f, .55f, .55f), Blob(0xFF30D158.toInt(), .3f, .95f, .5f))),
        Palette(0xFF1A1A1A.toInt(), listOf(Blob(0xFF8E8E93.toInt(), .3f, .25f, .7f), Blob(0xFF3A3A3C.toInt(), .8f, .8f, .8f))),
    )
    val count get() = palettes.size

    private fun file(c: Context) = File(c.filesDir, "wallpaper.jpg")

    /** Small preview bitmap of a built-in palette (for the picker). */
    fun preview(index: Int, w: Int = 120, h: Int = 260): ImageBitmap = paint(palettes[index], w, h).asImageBitmap()

    private fun paint(p: Palette, w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        cv.drawColor(p.base)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val d = max(w, h).toFloat()
        p.blobs.forEach { bl ->
            paint.shader = RadialGradient(bl.x * w, bl.y * h, bl.r * d, bl.color, bl.color and 0x00FFFFFF, Shader.TileMode.CLAMP)
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        }
        return b
    }

    suspend fun setCustom(c: Context, uri: Uri) = withContext(Dispatchers.IO) {
        runCatching {
            c.contentResolver.openInputStream(uri)?.use { input -> file(c).outputStream().use { input.copyTo(it) } }
        }
        withContext(Dispatchers.Main) { Prefs.wallpaper = -1 }
    }

    suspend fun load(c: Context) {
        val dm = c.resources.displayMetrics
        val w = dm.widthPixels / 2
        val h = dm.heightPixels / 2
        val idx = Prefs.wallpaper
        val blurR = Prefs.glassBlur
        val sat = Prefs.glassSaturation
        val res = withContext(Dispatchers.Default) {
            val src: Bitmap = if (idx < 0 && file(c).exists()) decodeCover(file(c).path, w, h)
                ?: paint(palettes[0], w, h) else paint(palettes[idx.coerceIn(0, palettes.size - 1)], w, h)
            SystemState.wallpaperRawTopLum = stripMedianLuminance(src, top = true)
            SystemState.wallpaperRawBottomLum = stripMedianLuminance(src, top = false)
            src to blur(src, blurR, sat)
        }
        sharp = res.first.asImageBitmap()
        blurred = res.second.asImageBitmap()
    }

    private fun decodeCover(path: String, w: Int, h: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        var s = 1
        while (o.outWidth / (s * 2) >= w && o.outHeight / (s * 2) >= h) s *= 2
        val bm = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
        val scale = max(w / bm.width.toFloat(), h / bm.height.toFloat())
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.translate((w - bm.width * scale) / 2f, (h - bm.height * scale) / 2f)
        cv.scale(scale, scale)
        cv.drawBitmap(bm, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    private fun stripMedianLuminance(b: Bitmap, top: Boolean): Float {
        val samples = ArrayList<Float>(64)
        val band = (b.height * 0.06f).toInt().coerceAtLeast(2)
        val yRange = if (top) 0 until band else (b.height - band).coerceAtLeast(0) until b.height
        val stepY = (band / 3).coerceAtLeast(1)
        val stepX = (b.width / 16).coerceAtLeast(1)
        for (y in yRange step stepY) {
            for (x in 0 until b.width step stepX) {
                val p = b.getPixel(x, y)
                val lum = (0.2126f * (p shr 16 and 255) + 0.7152f * (p shr 8 and 255) + 0.0722f * (p and 255)) / 255f
                samples.add(lum)
            }
        }
        if (samples.isEmpty()) return 0f
        samples.sort()
        return samples[samples.size / 2]
    }

    /** Downscale + 3-pass box blur (≈ gaussian) + saturation boost – cheap and very smooth when scaled up. */
    private fun blur(src: Bitmap, radius: Float, sat: Float): Bitmap {
        val f = 4
        val w = (src.width / f).coerceAtLeast(2)
        val h = (src.height / f).coerceAtLeast(2)
        val small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(small)
        val p = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(sat) })
        }
        cv.scale(w / src.width.toFloat(), h / src.height.toFloat())
        cv.drawBitmap(src, 0f, 0f, p)
        val r = (radius / f).toInt().coerceIn(0, 30)
        if (r == 0) return small
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        repeat(3) { boxH(px, tmp, w, h, r); boxV(tmp, px, w, h, r) }
        small.setPixels(px, 0, w, 0, 0, w, h)
        return small
    }

    private fun boxH(s: IntArray, d: IntArray, w: Int, h: Int, r: Int) {
        val div = 2 * r + 1
        for (y in 0 until h) {
            var ra = 0; var ga = 0; var ba = 0
            val row = y * w
            for (i in -r..r) { val p = s[row + i.coerceIn(0, w - 1)]; ra += p shr 16 and 255; ga += p shr 8 and 255; ba += p and 255 }
            for (x in 0 until w) {
                d[row + x] = (0xFF shl 24) or ((ra / div) shl 16) or ((ga / div) shl 8) or (ba / div)
                val a = s[row + (x + r + 1).coerceAtMost(w - 1)]; val b = s[row + (x - r).coerceAtLeast(0)]
                ra += (a shr 16 and 255) - (b shr 16 and 255); ga += (a shr 8 and 255) - (b shr 8 and 255); ba += (a and 255) - (b and 255)
            }
        }
    }

    private fun boxV(s: IntArray, d: IntArray, w: Int, h: Int, r: Int) {
        val div = 2 * r + 1
        for (x in 0 until w) {
            var ra = 0; var ga = 0; var ba = 0
            for (i in -r..r) { val p = s[i.coerceIn(0, h - 1) * w + x]; ra += p shr 16 and 255; ga += p shr 8 and 255; ba += p and 255 }
            for (y in 0 until h) {
                d[y * w + x] = (0xFF shl 24) or ((ra / div) shl 16) or ((ga / div) shl 8) or (ba / div)
                val a = s[(y + r + 1).coerceAtMost(h - 1) * w + x]; val b = s[(y - r).coerceAtLeast(0) * w + x]
                ra += (a shr 16 and 255) - (b shr 16 and 255); ga += (a shr 8 and 255) - (b shr 8 and 255); ba += (a and 255) - (b and 255)
            }
        }
    }
}
