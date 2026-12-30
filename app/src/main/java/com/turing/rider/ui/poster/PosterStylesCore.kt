package com.turing.rider.ui.poster

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/*
 * 17 gaya template tambahan (indeks 3..19). Gaya lama (0 Klasik, 1 Minimal, 2 Kartu) ada di PosterRenderer dan tidak diubah.
 * Hanya memakai android.graphics (tanpa android.text) agar tata letaknya bisa dirender dan diperiksa di JVM.
 */

internal enum class StatKey { DIST, DUR, MAX, AVG, STOPS }

internal class PStat(val key: StatKey, val label: String, val value: String)

internal class PosterData(
    val title: String,
    val date: String?,
    val rider: String,
    val stats: List<PStat>,
    val dest: String,
    val route: List<Pair<Double, Double>>,
    /** Titik berhenti (perjalanan kustom). Kosong untuk perjalanan GPS biasa. */
    val stops: List<Pair<Double, Double>> = emptyList(),
    /** Nama tempat yang dilewati (perjalanan kustom). */
    val via: List<String> = emptyList(),
    val maxKmh: Int = 0,
    val avgKmh: Int = 0
) {
    fun stat(k: StatKey): PStat? = stats.firstOrNull { it.key == k }
    fun v(k: StatKey): String? = stat(k)?.value
    val sub: String get() = listOfNotNull(date, rider.takeIf { it.isNotEmpty() }?.let { "oleh $it" }).joinToString("  \u2022  ")
}

internal object PosterStyles {
    const val FIRST = 3
    const val COUNT = 17
    const val LAST = FIRST + COUNT - 1
    const val FOOT = 130f

    fun isNew(style: Int) = style in FIRST..LAST

    /** Menggambar seluruh poster untuk [style]. @return warna watermark yang terbaca di atas gaya ini. */
    fun draw(style: Int, c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int = when (style) {
        3 -> motoGp(c, w, h, d, photo)
        4 -> neon(c, w, h, d, photo)
        5 -> retroSunset(c, w, h, d, photo)
        6 -> blueprint(c, w, h, d, photo)
        7 -> topo(c, w, h, d, photo)
        8 -> racingStripe(c, w, h, d, photo)
        9 -> passport(c, w, h, d, photo)
        10 -> polaroid(c, w, h, d, photo)
        11 -> ticket(c, w, h, d, photo)
        12 -> speedometer(c, w, h, d, photo)
        13 -> hud(c, w, h, d, photo)
        14 -> carbon(c, w, h, d, photo)
        15 -> adventure(c, w, h, d, photo)
        16 -> editorial(c, w, h, d, photo)
        17 -> pastel(c, w, h, d, photo)
        18 -> arcade(c, w, h, d, photo)
        19 -> mountain(c, w, h, d, photo)
        else -> Color.WHITE
    }
}

// ---------------------------------------------------------------------- helper umum

internal fun pt(
    color: Int, size: Float, bold: Boolean = false, align: Paint.Align = Paint.Align.LEFT,
    spacing: Float = 0f, alpha: Int = 255, face: Typeface? = null, italic: Boolean = false
): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    this.color = color
    this.alpha = alpha
    textSize = size
    val style = (if (bold) Typeface.BOLD else 0) or (if (italic) Typeface.ITALIC else 0)
    typeface = Typeface.create(face ?: Typeface.DEFAULT, style)
    textAlign = align
    letterSpacing = spacing
}

internal fun fill(color: Int, alpha: Int = 255): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    this.color = color; this.alpha = alpha; style = Paint.Style.FILL
}

internal fun stroke(color: Int, width: Float, alpha: Int = 255, round: Boolean = true): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    this.color = color; this.alpha = alpha; style = Paint.Style.STROKE; strokeWidth = width
    if (round) { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
}

internal fun withAlpha(color: Int, a: Int): Int = (color and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

/** Potong dengan "…" bila lebih lebar dari [maxW] (tanpa android.text). */
internal fun ellip(s: String, p: Paint, maxW: Float): String {
    if (p.measureText(s) <= maxW) return s
    var n = s.length
    while (n > 1 && p.measureText(s.substring(0, n) + "\u2026") > maxW) n--
    return s.substring(0, n).trimEnd() + "\u2026"
}

/** Kecilkan ukuran huruf hingga muat di [maxW] (minimal 55% dari ukuran awal), lalu potong bila masih kepanjangan. */
internal fun fitText(c: Canvas, s: String, x: Float, y: Float, p: Paint, maxW: Float) {
    val base = p.textSize
    var size = base
    while (size > base * 0.55f && p.apply { textSize = size }.measureText(s) > maxW) size -= base * 0.04f
    p.textSize = size
    c.drawText(ellip(s, p, maxW), x, y, p)
    p.textSize = base
}

/** Foto menutup seluruh kanvas (center-crop). */
internal fun cover(c: Canvas, w: Int, h: Int, photo: Bitmap) {
    val s = max(w.toFloat() / photo.width, h.toFloat() / photo.height)
    val sw = (w / s).toInt().coerceAtMost(photo.width)
    val sh = (h / s).toInt().coerceAtMost(photo.height)
    val l = (photo.width - sw) / 2
    val t = (photo.height - sh) / 2
    val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    c.drawBitmap(photo, Rect(l, t, l + sw, t + sh), RectF(0f, 0f, w.toFloat(), h.toFloat()), p)
}

/** Foto dalam kotak [box] (center-crop) dipotong ke [clip] bila ada. */
internal fun coverBox(c: Canvas, box: RectF, photo: Bitmap) {
    val s = max(box.width() / photo.width, box.height() / photo.height)
    val sw = (box.width() / s).toInt().coerceAtMost(photo.width)
    val sh = (box.height() / s).toInt().coerceAtMost(photo.height)
    val l = (photo.width - sw) / 2
    val t = (photo.height - sh) / 2
    c.drawBitmap(photo, Rect(l, t, l + sw, t + sh), box, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
}

/** Pseudo-noise halus deterministik (tanpa Random) untuk kontur, gunung, dll. */
internal fun wave(x: Double, seed: Double = 0.0): Double =
    (sin(x * 1.0 + seed) * 0.5 + sin(x * 2.3 + seed * 1.7) * 0.3 + sin(x * 4.1 + seed * 2.9) * 0.2)

// ---------------------------------------------------------------------- proyeksi rute

internal class RouteMap(val pts: List<Pair<Double, Double>>, val box: RectF) {
    private val minLat: Double; private val maxLat: Double; private val minLon: Double
    private val kx: Double; private val scale: Double; private val ox: Double; private val oy: Double

    init {
        var a = Double.MAX_VALUE; var b = -Double.MAX_VALUE; var cc = Double.MAX_VALUE; var dd = -Double.MAX_VALUE
        for ((la, lo) in pts) { a = min(a, la); b = max(b, la); cc = min(cc, lo); dd = max(dd, lo) }
        minLat = a; maxLat = b; minLon = cc
        kx = cos(Math.toRadians((a + b) / 2.0))
        val dx = max((dd - cc) * kx, 1e-7)
        val dy = max(b - a, 1e-7)
        scale = min(box.width() / dx, box.height() / dy)
        ox = box.left + (box.width() - dx * scale) / 2.0
        oy = box.top + (box.height() - dy * scale) / 2.0
    }

    fun x(p: Pair<Double, Double>) = (ox + (p.second - minLon) * kx * scale).toFloat()
    fun y(p: Pair<Double, Double>) = (oy + (maxLat - p.first) * scale).toFloat()

    fun path(): Path {
        val path = Path()
        pts.forEachIndexed { i, p -> if (i == 0) path.moveTo(x(p), y(p)) else path.lineTo(x(p), y(p)) }
        return path
    }
}

/** Jalur dengan cahaya berlapis (menggantikan blur agar identik di semua versi Android). */
internal fun drawRoute(c: Canvas, rm: RouteMap, color: Int, stroke: Float, glow: Boolean = true, core: Int? = null) {
    val path = rm.path()
    if (glow) {
        c.drawPath(path, stroke(color, stroke * 4.2f, 28))
        c.drawPath(path, stroke(color, stroke * 2.6f, 60))
    }
    c.drawPath(path, stroke(color, stroke))
    if (core != null) c.drawPath(path, stroke(core, stroke * 0.35f))
}

internal fun dotMark(c: Canvas, x: Float, y: Float, r: Float, color: Int, ring: Int = Color.WHITE) {
    c.drawCircle(x, y, r + 4f, fill(ring))
    c.drawCircle(x, y, r, fill(color))
}

internal fun endMarks(c: Canvas, rm: RouteMap, r: Float, start: Int = 0xFF22C55E.toInt(), end: Int = 0xFFF97316.toInt(), ring: Int = Color.WHITE) {
    if (rm.pts.size < 2) return
    dotMark(c, rm.x(rm.pts.first()), rm.y(rm.pts.first()), r, start, ring)
    dotMark(c, rm.x(rm.pts.last()), rm.y(rm.pts.last()), r, end, ring)
}

/** Titik berhenti bernomor (1..n). */
internal fun stopMarks(c: Canvas, rm: RouteMap, stops: List<Pair<Double, Double>>, r: Float, fillC: Int, textC: Int, ring: Int = Color.WHITE) {
    stops.forEachIndexed { i, s ->
        val x = rm.x(s); val y = rm.y(s)
        c.drawCircle(x, y, r + 3f, fill(ring))
        c.drawCircle(x, y, r, fill(fillC))
        c.drawText("${i + 1}", x, y + r * 0.36f, pt(textC, r * 1.05f, true, Paint.Align.CENTER))
    }
}

internal fun hasRoute(d: PosterData) = d.route.size >= 2

internal fun polar(cx: Float, cy: Float, r: Float, deg: Double): Pair<Float, Float> =
    (cx + r * cos(deg * PI / 180.0)).toFloat() to (cy + r * sin(deg * PI / 180.0)).toFloat()

/** Pecah [s] menjadi paling banyak [maxLines] baris yang muat di [maxW]; baris terakhir dipotong dengan "…". */
internal fun wrapLines(s: String, p: Paint, maxW: Float, maxLines: Int): List<String> {
    val words = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    val lines = ArrayList<String>()
    var cur = ""
    var i = 0
    while (i < words.size) {
        val next = if (cur.isEmpty()) words[i] else cur + " " + words[i]
        if (p.measureText(next) <= maxW || cur.isEmpty()) { cur = next; i++ }
        else {
            lines += cur; cur = ""
            if (lines.size == maxLines - 1) { lines += ellip(words.drop(i).joinToString(" "), p, maxW); return lines }
        }
    }
    if (cur.isNotEmpty()) lines += ellip(cur, p, maxW)
    return lines.take(maxLines)
}
