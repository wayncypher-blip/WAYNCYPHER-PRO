package com.wayncypher.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import java.io.ByteArrayOutputStream

/** Gallery photos shown as artwork in the media notification and on the lock screen. */
object Slides {
    private val cache = LruCache<String, ByteArray>(8)

    fun on(): Boolean = Prefs.sp.getBoolean("slides_on", false)

    fun list(): List<String> = Prefs.getList("slides_json", "slides")

    fun saveList(l: List<String>) = Prefs.putList("slides_json", "slides", l)

    fun bytes(ctx: Context, u: String): ByteArray? {
        cache.get(u)?.let { return it }
        val res = runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(Uri.parse(u))?.use { BitmapFactory.decodeStream(it, null, opts) }
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
            var s = 1
            while (opts.outWidth / s > 1400 || opts.outHeight / s > 1400) s *= 2
            val o2 = BitmapFactory.Options().apply { inSampleSize = s }
            val bmp = ctx.contentResolver.openInputStream(Uri.parse(u))?.use { BitmapFactory.decodeStream(it, null, o2) }
            if (bmp == null) null else {
                val side = minOf(bmp.width, bmp.height)
                val sq = Bitmap.createBitmap(bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side)
                val sc = Bitmap.createScaledBitmap(sq, 640, 640, true)
                val bo = ByteArrayOutputStream()
                sc.compress(Bitmap.CompressFormat.JPEG, 86, bo)
                if (sc !== sq) sc.recycle()
                if (sq !== bmp) sq.recycle()
                bmp.recycle()
                bo.toByteArray()
            }
        }.getOrNull()
        if (res != null) cache.put(u, res)
        return res
    }
}
