package com.turing.rider.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import kotlin.math.max

/**
 * Membuat ikon marker teman: "pil" nama di atas, titik berwarna (dengan panah arah) di bawah.
 * OSMdroid tidak punya label permanen, jadi nama digambar langsung ke dalam bitmap ikon.
 *
 * Titik marker (pusat lingkaran) ada di posisi GPS teman; [Result.anchorY] dipakai sebagai anchor vertikal.
 * Teman offline digambar abu-abu dan transparan; teman yang sedang dipilih diberi cincin lebih tebal.
 * Hasil di-cache per kombinasi nama/warna/status/arah (dibulatkan 15°).
 */
class FriendMarkerIcons(private val context: Context) {

    class Result(val drawable: BitmapDrawable, val anchorY: Float)

    private val density = context.resources.displayMetrics.density
    private val cache = LruCache<String, Result>(64)

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * density
        isFakeBoldText = true
        color = 0xFF111827.toInt()
    }
    private val pillFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); style = Paint.Style.FILL }
    private val arrow = Path()

    fun icon(name: String, color: Int, online: Boolean, selected: Boolean, bearing: Float, sos: Boolean = false): Result {
        val bucket = if (bearing >= 0f) ((bearing + 7.5f) / 15f).toInt() % 24 else -1
        val key = "$name|$color|$online|$selected|$bucket|$sos"
        cache.get(key)?.let { return it }
        return render(name, color, online, selected, bucket, sos).also { cache.put(key, it) }
    }

    private fun render(name: String, color: Int, online: Boolean, selected: Boolean, bucket: Int, sos: Boolean): Result {
        val text = if (sos) "SOS · $name" else name
        val label = if (text.length > MAX_LABEL) text.take(MAX_LABEL - 1) + "…" else text
        val accent = when { sos -> SOS_RED; online -> color; else -> 0xFF9CA3AF.toInt() }
        val alpha = if (online || sos) 255 else 170

        val padX = 8f * density
        val padY = 4f * density
        val textW = textPaint.measureText(label)
        val fm = textPaint.fontMetrics
        val textH = fm.descent - fm.ascent
        val pillW = textW + 2 * padX
        val pillH = textH + 2 * padY

        val dotR = (if (selected || sos) 14f else 11f) * density
        val ring = 2.5f * density
        val gap = 3f * density
        val dotD = 2 * (dotR + ring)

        val w = (max(pillW, dotD) + 4f * density).toInt() + 2
        val h = (pillH + gap + dotD + 4f * density).toInt() + 2
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = w / 2f

        // Pil nama
        val top = 2f * density
        val pill = RectF(cx - pillW / 2f, top, cx + pillW / 2f, top + pillH)
        pillFill.color = if (sos) SOS_RED else 0xFFFFFFFF.toInt()
        pillFill.alpha = if (online || sos) 245 else 200
        c.drawRoundRect(pill, pillH / 2f, pillH / 2f, pillFill)
        stroke.color = accent
        stroke.strokeWidth = (if (selected) 2.5f else 1.6f) * density
        stroke.alpha = alpha
        c.drawRoundRect(pill, pillH / 2f, pillH / 2f, stroke)
        textPaint.color = if (sos) 0xFFFFFFFF.toInt() else 0xFF111827.toInt()
        textPaint.alpha = alpha
        c.drawText(label, cx - textW / 2f, pill.top + padY - fm.ascent, textPaint)

        // Titik warna + cincin putih
        val cy = pill.bottom + gap + ring + dotR
        c.drawCircle(cx, cy, dotR + ring, white)
        dotFill.color = accent
        dotFill.alpha = alpha
        c.drawCircle(cx, cy, dotR, dotFill)

        if (bucket >= 0) {
            // Panah arah gerak (utara = atas), diputar sesuai arah
            c.save()
            c.rotate(bucket * 15f, cx, cy)
            arrow.reset()
            arrow.moveTo(cx, cy - dotR * 0.62f)
            arrow.lineTo(cx + dotR * 0.5f, cy + dotR * 0.5f)
            arrow.lineTo(cx, cy + dotR * 0.2f)
            arrow.lineTo(cx - dotR * 0.5f, cy + dotR * 0.5f)
            arrow.close()
            c.drawPath(arrow, white)
            c.restore()
        } else {
            c.drawCircle(cx, cy, dotR * 0.32f, white)
        }

        return Result(BitmapDrawable(context.resources, bmp), cy / h)
    }

    private companion object {
        const val MAX_LABEL = 18
        const val SOS_RED = 0xFFDC2626.toInt()
    }
}
