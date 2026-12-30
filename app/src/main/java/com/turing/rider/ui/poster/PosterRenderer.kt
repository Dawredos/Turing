package com.turing.rider.ui.poster

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.DateFormat
import com.turing.rider.R
import com.turing.rider.customtrip.TripExtras
import com.turing.rider.data.TrackCodec
import com.turing.rider.data.TripEntity
import com.turing.rider.ui.profile.formatDuration
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

data class PosterConfig(
    val style: Int = 0,          // 0 Klasik, 1 Minimal, 2 Kartu, 3..19 gaya tambahan (lihat PosterStyles)
    val story: Boolean = false,  // false = 4:5, true = 9:16
    val title: String = "",
    val showRoute: Boolean = true,
    val showDistance: Boolean = true,
    val showDuration: Boolean = true,
    val showMax: Boolean = true,
    val showAvg: Boolean = true,
    val showDate: Boolean = true,
    val showDest: Boolean = true,
    val showRider: Boolean = true,
    /** Titik berhenti (hanya perjalanan kustom, hanya gaya baru 3..19). */
    val showStops: Boolean = true
)

/** Menggambar template perjalanan (foto latar, rute, detail, watermark) ke Bitmap. Tidak butuh internet. */
object PosterRenderer {
    const val W = 1080
    const val WATERMARK = "Created by MyTuring"
    private const val FOOT = 130f // area bawah yang dicadangkan untuk watermark
    private const val ROUTE = 0xFF34D399.toInt()

    fun hasRoute(t: TripEntity): Boolean = TrackCodec.decode(t.track).size >= 2

    fun render(ctx: Context, trip: TripEntity, cfg: PosterConfig, photo: Bitmap?, rider: String, extras: TripExtras? = null): Bitmap {
        val h = if (cfg.story) 1920 else 1350
        val bmp = Bitmap.createBitmap(W, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val extra = PosterStyles.isNew(cfg.style)
        if (!extra) drawBackground(c, h, photo) // gaya baru menggambar latarnya sendiri

        val title = cfg.title.trim().ifEmpty { ctx.getString(R.string.poster_default_title) }
        val date = DateFormat.format("d MMMM yyyy", trip.id).toString()
        val stats = ArrayList<Pair<String, String>>()
        val typed = ArrayList<PStat>() // untuk gaya baru (bertanda jenis statistik)
        val avg = extras?.avgKmh?.takeIf { it > 0 }?.toFloat()
            ?: if (trip.durationMs > 0) trip.distanceM / 1000f / (trip.durationMs / 3_600_000f) else 0f
        if (cfg.showDistance) {
            val v = String.format(Locale("id", "ID"), "%.1f km", trip.distanceM / 1000f)
            stats += ctx.getString(R.string.poster_l_distance) to v
            typed += PStat(StatKey.DIST, ctx.getString(R.string.poster_l_distance), v)
        }
        if (cfg.showDuration) {
            val v = formatDuration(ctx, trip.durationMs)
            stats += ctx.getString(R.string.poster_l_duration) to v
            typed += PStat(StatKey.DUR, ctx.getString(R.string.poster_l_duration), v)
        }
        if (cfg.showMax) {
            val v = "${trip.maxSpeedKmh} km/j"
            stats += ctx.getString(R.string.poster_l_max) to v
            typed += PStat(StatKey.MAX, ctx.getString(R.string.poster_l_max), v)
        }
        if (cfg.showAvg) {
            val v = String.format(Locale("id", "ID"), "%.0f km/j", avg)
            stats += ctx.getString(R.string.poster_l_avg) to v
            typed += PStat(StatKey.AVG, ctx.getString(R.string.poster_l_avg), v)
        }
        if (cfg.showStops && extras != null && extras.stops > 0) {
            typed += PStat(StatKey.STOPS, ctx.getString(R.string.poster_l_stops), "${extras.stops}x")
        }
        val dest = if (cfg.showDest && trip.dest.isNotBlank()) trip.dest else ""
        val riderTxt = if (cfg.showRider && rider.isNotBlank()) rider else ""
        val route = if (cfg.showRoute) TrackCodec.decode(trip.track) else emptyList()

        if (extra) {
            val data = PosterData(
                title = title, date = date.takeIf { cfg.showDate }, rider = riderTxt, stats = typed, dest = dest, route = route,
                stops = if (cfg.showRoute && cfg.showStops && extras != null) extras.stopPoints else emptyList(),
                via = extras?.via.orEmpty(), maxKmh = trip.maxSpeedKmh, avgKmh = avg.toInt()
            )
            val wm = PosterStyles.draw(cfg.style, c, W, h, data, photo)
            drawWatermark(c, h, wm)
        } else {
            when (cfg.style) {
                1 -> minimal(c, h, title, date.takeIf { cfg.showDate }, riderTxt, stats, dest, route)
                2 -> card(c, h, title, date.takeIf { cfg.showDate }, riderTxt, stats, dest, route)
                else -> classic(c, h, title, date.takeIf { cfg.showDate }, riderTxt, stats, dest, route)
            }
            drawWatermark(c, h)
        }
        return bmp
    }

    // ------------------------------------------------------------------ latar

    private fun drawBackground(c: Canvas, h: Int, photo: Bitmap?) {
        if (photo != null) {
            val s = max(W.toFloat() / photo.width, h.toFloat() / photo.height)
            val m = Matrix()
            m.postScale(s, s)
            m.postTranslate((W - photo.width * s) / 2f, (h - photo.height * s) / 2f)
            c.drawBitmap(photo, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        } else {
            val p = Paint()
            p.shader = LinearGradient(0f, 0f, W.toFloat(), h.toFloat(), 0xFF064E3B.toInt(), 0xFF0B1220.toInt(), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, W.toFloat(), h.toFloat(), p)
        }
        val bottom = Paint()
        bottom.shader = LinearGradient(0f, h * 0.28f, 0f, h.toFloat(), 0x00000000, 0xEE000000.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, h * 0.28f, W.toFloat(), h.toFloat(), bottom)
        val top = Paint()
        top.shader = LinearGradient(0f, 0f, 0f, h * 0.22f, 0x99000000.toInt(), 0x00000000, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, W.toFloat(), h * 0.22f, top)
    }

    private fun drawWatermark(c: Canvas, h: Int, color: Int = 0xFFFFFFFF.toInt()) {
        val p = text(color, 30f, bold = true, align = Paint.Align.RIGHT)
        p.alpha = 235
        c.drawText(WATERMARK, W - 48f, h - 48f, p)
    }

    // ------------------------------------------------------------------ gaya

    private fun classic(c: Canvas, h: Int, title: String, date: String?, rider: String,
                        stats: List<Pair<String, String>>, dest: String, route: List<Pair<Double, Double>>) {
        val maxW = W - 128f
        c.drawText(ellipsize(title, text(Color.WHITE, 68f, true), maxW), 64f, 130f, text(Color.WHITE, 68f, true))
        var y = 130f
        if (date != null) { y += 54f; c.drawText(date, 64f, y, text(Color.WHITE, 34f, false, alpha = 215)) }
        if (rider.isNotEmpty()) { y += 48f; c.drawText(ellipsize("oleh $rider", text(Color.WHITE, 32f, false), maxW), 64f, y, text(Color.WHITE, 32f, false, alpha = 200)) }

        val rows = (stats.size + 1) / 2
        val destH = if (dest.isNotEmpty()) 120f else 0f
        val gridTop = h - FOOT - rows * 150f - destH
        if (route.size >= 2) {
            val box = RectF(90f, y + 70f, W - 90f, gridTop - 40f)
            if (box.height() > 220f) drawRoute(c, route, box, 11f, ROUTE)
        }
        drawGrid(c, stats, 64f, gridTop, W - 128f, Color.WHITE)
        if (dest.isNotEmpty()) drawDest(c, dest, 64f, h - FOOT - 50f, maxW, Color.WHITE)
    }

    private fun minimal(c: Canvas, h: Int, title: String, date: String?, rider: String,
                        stats: List<Pair<String, String>>, dest: String, route: List<Pair<Double, Double>>) {
        val maxW = W - 128f
        c.drawText(ellipsize(title.uppercase(Locale.getDefault()), text(Color.WHITE, 36f, true, spacing = 0.18f), maxW), 64f, 120f, text(Color.WHITE, 36f, true, spacing = 0.18f))
        val sub = listOfNotNull(date, rider.takeIf { it.isNotEmpty() }).joinToString("  •  ")
        if (sub.isNotEmpty()) c.drawText(ellipsize(sub, text(Color.WHITE, 30f, false), maxW), 64f, 170f, text(Color.WHITE, 30f, false, alpha = 200))

        if (route.size >= 2) drawRoute(c, route, RectF(110f, 230f, W - 110f, h * 0.60f), 9f, Color.WHITE)

        val big = stats.firstOrNull()
        val rest = if (stats.size > 1) stats.drop(1) else emptyList()
        var y = h - FOOT - (if (dest.isNotEmpty()) 130f else 30f)
        if (rest.isNotEmpty()) {
            val line = rest.joinToString("   |   ") { it.second }
            c.drawText(ellipsize(line, text(Color.WHITE, 38f, true), maxW), 64f, y, text(Color.WHITE, 38f, true))
            y -= 78f
        }
        if (big != null) {
            c.drawText(big.second, 64f, y, text(Color.WHITE, 168f, true))
            c.drawText(big.first, 68f, y - 168f - 8f, text(Color.WHITE, 28f, false, alpha = 190, spacing = 0.12f))
        }
        if (dest.isNotEmpty()) drawDest(c, dest, 64f, h - FOOT - 40f, maxW, Color.WHITE)
    }

    private fun card(c: Canvas, h: Int, title: String, date: String?, rider: String,
                     stats: List<Pair<String, String>>, dest: String, route: List<Pair<Double, Double>>) {
        val maxW = W - 128f
        c.drawText(ellipsize(title, text(Color.WHITE, 68f, true), maxW), 64f, 130f, text(Color.WHITE, 68f, true))
        val sub = listOfNotNull(date, rider.takeIf { it.isNotEmpty() }.let { r -> r?.let { "oleh $it" } }).joinToString("  •  ")
        if (sub.isNotEmpty()) c.drawText(ellipsize(sub, text(Color.WHITE, 32f, false), maxW), 64f, 186f, text(Color.WHITE, 32f, false, alpha = 210))

        val cardH = if (h > 1500) 760f else 600f
        val rect = RectF(48f, h - FOOT - cardH, W - 48f, h - FOOT)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        bg.color = 0xF2FFFFFF.toInt()
        c.drawRoundRect(rect, 56f, 56f, bg)

        val pad = 40f
        val dark = 0xFF111827.toInt()
        val gray = 0xFF4B5563.toInt()
        var textLeft = rect.left + pad
        if (route.size >= 2) {
            val side = min(380f, rect.height() - pad * 2)
            val rb = RectF(rect.left + pad, rect.top + pad, rect.left + pad + side, rect.top + pad + side)
            val rp = Paint(Paint.ANTI_ALIAS_FLAG)
            rp.color = 0xFF0B1220.toInt()
            c.drawRoundRect(rb, 36f, 36f, rp)
            drawRoute(c, route, RectF(rb.left + 28f, rb.top + 28f, rb.right - 28f, rb.bottom - 28f), 8f, ROUTE)
            textLeft = rb.right + 36f
        }
        var y = rect.top + pad + 56f
        val lineH = (rect.height() - pad * 2 - (if (dest.isNotEmpty()) 90f else 0f)) / max(stats.size, 1)
        val tw = rect.right - pad - textLeft
        for ((label, value) in stats) {
            c.drawText(label, textLeft, y - 14f, text(gray, 26f, false, spacing = 0.1f))
            c.drawText(ellipsize(value, text(dark, 64f, true), tw), textLeft, y + 46f, text(dark, 64f, true))
            y += min(lineH, 130f)
        }
        if (dest.isNotEmpty()) {
            val p = text(dark, 34f, true)
            c.drawText(ellipsize("Tujuan: $dest", p, rect.width() - pad * 2), rect.left + pad, rect.bottom - pad - 8f, p)
        }
    }

    // ------------------------------------------------------------------ bagian

    private fun drawGrid(c: Canvas, stats: List<Pair<String, String>>, left: Float, top: Float, width: Float, color: Int) {
        val colW = width / 2f
        stats.forEachIndexed { i, (label, value) ->
            val x = left + (i % 2) * colW
            val y = top + (i / 2) * 150f
            c.drawText(label, x, y + 36f, text(color, 26f, false, alpha = 190, spacing = 0.12f))
            c.drawText(ellipsize(value, text(color, 74f, true), colW - 24f), x, y + 112f, text(color, 74f, true))
        }
    }

    private fun drawDest(c: Canvas, dest: String, x: Float, baseline: Float, maxW: Float, color: Int) {
        c.drawText("TUJUAN", x, baseline - 52f, text(color, 24f, false, alpha = 190, spacing = 0.14f))
        val p = text(color, 44f, true)
        c.drawText(ellipsize(dest, p, maxW), x, baseline, p)
    }

    /** Menggambar jalur dalam kotak [box] tanpa merusak rasio (koreksi lintang). */
    private fun drawRoute(c: Canvas, pts: List<Pair<Double, Double>>, box: RectF, stroke: Float, color: Int) {
        var minLat = Double.MAX_VALUE; var maxLat = -Double.MAX_VALUE
        var minLon = Double.MAX_VALUE; var maxLon = -Double.MAX_VALUE
        for ((la, lo) in pts) {
            minLat = min(minLat, la); maxLat = max(maxLat, la)
            minLon = min(minLon, lo); maxLon = max(maxLon, lo)
        }
        val kx = cos(Math.toRadians((minLat + maxLat) / 2.0))
        val dx = max((maxLon - minLon) * kx, 1e-7)
        val dy = max(maxLat - minLat, 1e-7)
        val scale = min(box.width() / dx, box.height() / dy)
        val ox = box.left + (box.width() - dx * scale) / 2.0
        val oy = box.top + (box.height() - dy * scale) / 2.0
        fun px(p: Pair<Double, Double>) = (ox + (p.second - minLon) * kx * scale).toFloat()
        fun py(p: Pair<Double, Double>) = (oy + (maxLat - p.first) * scale).toFloat()

        val path = Path()
        pts.forEachIndexed { i, p -> if (i == 0) path.moveTo(px(p), py(p)) else path.lineTo(px(p), py(p)) }
        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = stroke * 2.6f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            this.color = color; alpha = 70
        }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            this.color = color
        }
        c.drawPath(path, glow)
        c.drawPath(path, line)
        dot(c, px(pts.first()), py(pts.first()), stroke * 1.9f, 0xFF22C55E.toInt())
        dot(c, px(pts.last()), py(pts.last()), stroke * 1.9f, 0xFFF97316.toInt())
    }

    private fun dot(c: Canvas, x: Float, y: Float, r: Float, color: Int) {
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Color.WHITE }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        c.drawCircle(x, y, r + 4f, ring)
        c.drawCircle(x, y, r, fill)
    }

    private fun text(color: Int, size: Float, bold: Boolean, align: Paint.Align = Paint.Align.LEFT,
                     alpha: Int = 255, spacing: Float = 0f): TextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            this.alpha = alpha
            textSize = size
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            textAlign = align
            letterSpacing = spacing
            if (Color.alpha(color) == 255 && Color.red(color) > 200) setShadowLayer(8f, 0f, 2f, 0x99000000.toInt())
        }

    private fun ellipsize(s: String, p: TextPaint, maxW: Float): String =
        TextUtils.ellipsize(s, p, maxW, TextUtils.TruncateAt.END).toString()
}
