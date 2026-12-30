package com.turing.rider.ui.poster

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val FOOT = PosterStyles.FOOT

// ============================================================================ 8. Racing Stripe (livery)
internal fun racingStripe(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    val navy = 0xFF0B2545.toInt(); val orange = 0xFFFF6A13.toInt()
    c.drawRect(0f, 0f, W, H, Paint().apply { shader = LinearGradient(0f, 0f, 0f, H, 0xFF8FD3EE.toInt(), 0xFF5BB5DA.toInt(), Shader.TileMode.CLAMP) })
    if (photo != null) { cover(c, w, h, photo); c.drawRect(0f, 0f, W, H, fill(0xFF5BB5DA.toInt(), 150)) }
    // dua pita oranye miring melintang
    c.save()
    c.rotate(-17f, W / 2, H * 0.42f)
    val y0 = H * 0.30f
    c.drawRect(-W, y0, 2 * W, y0 + 96f, fill(orange))
    c.drawRect(-W, y0 + 126f, 2 * W, y0 + 168f, fill(orange))
    c.restore()

    // label judul miring (putih)
    val lab = Path().apply { moveTo(40f, 80f); lineTo(W - 150f, 80f); lineTo(W - 200f, 232f); lineTo(40f, 232f); close() }
    c.drawPath(lab, fill(Color.WHITE))
    c.drawPath(Path().apply { moveTo(40f, 232f); lineTo(W - 200f, 232f); lineTo(W - 207f, 250f); lineTo(40f, 250f); close() }, fill(navy))
    fitText(c, d.title.uppercase(), 76f, 178f, pt(navy, 80f, true, italic = true, spacing = 0.01f), W - 350f)
    if (d.sub.isNotEmpty()) c.drawText(ellip(d.sub, pt(navy, 30f), W - 100f), 56f, 300f, pt(navy, 30f, true, italic = true))

    // panel statistik navy di bawah
    val rows = (d.stats.size + 1) / 2
    val destH = if (d.dest.isNotEmpty()) 118f else 0f
    val panelH = rows * 128f + 44f + destH
    val panel = RectF(40f, H - FOOT - panelH, W - 40f, H - FOOT)
    if (hasRoute(d)) {
        val box = RectF(110f, 360f, W - 110f, panel.top - 40f)
        if (box.height() > 160f) {
            val rm = RouteMap(d.route, box)
            val path = rm.path()
            c.drawPath(path, stroke(Color.WHITE, 24f)); c.drawPath(path, stroke(navy, 12f))
            endMarks(c, rm, 15f, 0xFF16A34A.toInt(), orange, Color.WHITE)
            stopMarks(c, rm, d.stops, 17f, Color.WHITE, navy, navy)
        }
    }
    if (d.stats.isNotEmpty() || d.dest.isNotEmpty()) {
        c.drawRoundRect(panel, 10f, 10f, fill(navy))
        c.drawRect(panel.left, panel.top, panel.left + 14f, panel.bottom, fill(orange))
    }
    val cw = (panel.width() - 80f) / 2f
    d.stats.forEachIndexed { n, s ->
        val x = panel.left + 44f + (n % 2) * cw; val y = panel.top + 24f + (n / 2) * 128f
        c.drawText(s.label.uppercase(), x, y + 30f, pt(orange, 23f, true, spacing = 0.12f, italic = true))
        fitText(c, s.value, x, y + 96f, pt(Color.WHITE, 64f, true, italic = true), cw - 30f)
    }
    if (d.dest.isNotEmpty()) {
        val y = panel.bottom - 80f
        c.drawLine(panel.left + 44f, y - 14f, panel.right - 40f, y - 14f, stroke(Color.WHITE, 2f, 80, false))
        c.drawText("TUJUAN", panel.left + 44f, y + 14f, pt(orange, 21f, true, spacing = 0.14f))
        fitText(c, d.dest, panel.left + 44f, y + 62f, pt(Color.WHITE, 42f, true, italic = true), panel.width() - 90f)
    }
    return navy
}

// ============================================================================ 9. Paspor / cap
internal fun passport(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    val ink = 0xFF4A3520.toInt(); val blue = 0xFF1E3A8A.toInt(); val red = 0xFFB91C1C.toInt()
    c.drawRect(0f, 0f, W, H, fill(0xFFF0E2BF.toInt()))
    if (photo != null) { cover(c, w, h, photo); c.drawRect(0f, 0f, W, H, fill(0xFFF0E2BF.toInt(), 205)) }
    // serat kertas
    var y = 0f; var n = 0
    while (y < H) { c.drawLine(0f, y, W, y + wave(n * 0.7).toFloat() * 6f, stroke(0xFFB89B6A.toInt(), 1.2f, 40, false)); y += 14f; n++ }
    c.drawRect(36f, 36f, W - 36f, H - 104f, stroke(ink, 5f, 230, false))
    c.drawRect(52f, 52f, W - 52f, H - 120f, stroke(ink, 2f, 200, false))

    val mono = Typeface.MONOSPACE
    c.drawText("PASPOR PERJALANAN  \u2022  MYTURING", W / 2, 120f, pt(ink, 26f, true, Paint.Align.CENTER, 0.2f, face = mono))
    fitText(c, d.title.uppercase(), W / 2, 206f, pt(ink, 76f, true, Paint.Align.CENTER, face = Typeface.SERIF), W - 150f)
    if (d.sub.isNotEmpty()) c.drawText(ellip(d.sub, pt(ink, 28f), W - 150f), W / 2, 256f, pt(ink, 28f, false, Paint.Align.CENTER, face = mono, alpha = 210))

    val rows = d.stats.size
    val listH = rows * 70f + (if (d.dest.isNotEmpty()) 140f else 0f)
    val listTop = H - FOOT - 50f - listH
    // halaman visa untuk rute
    val visa = RectF(96f, 300f, W - 96f, listTop - 40f)
    if (visa.height() > 220f) {
        c.drawRoundRect(visa, 14f, 14f, fill(Color.WHITE, 70))
        c.drawRoundRect(visa, 14f, 14f, stroke(ink, 3f, 170).apply { pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f) })
        if (hasRoute(d)) {
            val rm = RouteMap(d.route, RectF(visa.left + 70f, visa.top + 60f, visa.right - 70f, visa.bottom - 60f))
            val path = rm.path()
            c.drawPath(path, stroke(ink, 7f, 235).apply { pathEffect = DashPathEffect(floatArrayOf(2f, 18f), 0f) })
            endMarks(c, rm, 12f, 0xFF2E7D32.toInt(), red, ink)
            stopMarks(c, rm, d.stops, 15f, 0xFFF9A825.toInt(), ink, ink)
        }
        // cap bulat BERANGKAT
        val cx = visa.left + 170f; val cy = visa.bottom - 120f
        c.save(); c.rotate(-14f, cx, cy)
        c.drawCircle(cx, cy, 98f, stroke(blue, 6f, 205)); c.drawCircle(cx, cy, 82f, stroke(blue, 2.5f, 205))
        c.drawText("BERANGKAT", cx, cy - 8f, pt(blue, 22f, true, Paint.Align.CENTER, 0.1f, alpha = 210, face = mono))
        c.drawText(d.date ?: "", cx, cy + 24f, pt(blue, 17f, true, Paint.Align.CENTER, alpha = 210, face = mono))
        c.restore()
        // cap persegi TIBA
        val rx = visa.right - 270f; val ry = visa.top + 70f
        c.save(); c.rotate(9f, rx + 120f, ry + 50f)
        c.drawRect(rx, ry, rx + 240f, ry + 100f, stroke(red, 6f, 215, false)); c.drawRect(rx + 9f, ry + 9f, rx + 231f, ry + 91f, stroke(red, 2f, 215, false))
        c.drawText("TIBA", rx + 120f, ry + 46f, pt(red, 36f, true, Paint.Align.CENTER, 0.15f, alpha = 215, face = mono))
        if (d.dest.isNotEmpty()) c.drawText(ellip(d.dest.uppercase(), pt(red, 17f, true, Paint.Align.CENTER, face = mono), 214f), rx + 120f, ry + 78f, pt(red, 17f, true, Paint.Align.CENTER, alpha = 215, face = mono))
        c.restore()
    }
    // daftar data bergaya mesin tik dengan titik penghubung
    var ly = listTop + 50f
    for (s in d.stats) {
        val lp = pt(ink, 30f, false, face = mono); val vp = pt(ink, 36f, true, Paint.Align.RIGHT, face = mono)
        c.drawText(s.label.uppercase(), 96f, ly, lp)
        val vx = W - 96f
        c.drawText(ellip(s.value, vp, 420f), vx, ly, vp)
        val lw = lp.measureText(s.label.uppercase()); val vw = min(vp.measureText(s.value), 420f)
        c.drawLine(96f + lw + 14f, ly - 6f, vx - vw - 14f, ly - 6f, stroke(ink, 2.5f, 150, false).apply { pathEffect = DashPathEffect(floatArrayOf(3f, 9f), 0f) })
        ly += 70f
    }
    if (d.dest.isNotEmpty()) {
        c.drawText("TUJUAN AKHIR", 96f, ly + 22f, pt(ink, 22f, false, spacing = 0.16f, face = mono, alpha = 200))
        fitText(c, d.dest, 96f, ly + 76f, pt(ink, 46f, true, face = Typeface.SERIF), W - 192f)
    }
    return ink
}

// ============================================================================ 10. Polaroid
internal fun polaroid(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    c.drawRect(0f, 0f, W, H, Paint().apply { shader = LinearGradient(0f, 0f, W, H, 0xFFE0D3BC.toInt(), 0xFFB7A584.toInt(), Shader.TileMode.CLAMP) })
    // tekstur garis papan
    var y = 0f; while (y < H) { c.drawLine(0f, y, W, y, stroke(0xFF8B7655.toInt(), 2f, 28, false)); y += 38f }

    val fw = 880f; val fh = min(H - FOOT - 120f, if (H > 1500f) 1380f else 1080f)
    val l = (W - fw) / 2f; val t = 70f + max(0f, (H - FOOT - 70f - fh) / 2f)
    c.save()
    c.rotate(-2.6f, W / 2, t + fh / 2)
    c.drawRect(l + 14f, t + 22f, l + fw + 14f, t + fh + 22f, fill(Color.BLACK, 60))   // bayangan
    c.drawRect(l, t, l + fw, t + fh, fill(0xFFFDFCF8.toInt()))
    val win = RectF(l + 40f, t + 40f, l + fw - 40f, t + 40f + (fw - 80f) * 0.98f)
    if (photo != null) {
        coverBox(c, win, photo)
        if (hasRoute(d)) {
            val rm = RouteMap(d.route, RectF(win.right - 330f, win.top + 30f, win.right - 30f, win.top + 300f))
            c.drawRoundRect(RectF(win.right - 350f, win.top + 16f, win.right - 16f, win.top + 316f), 24f, 24f, fill(Color.BLACK, 110))
            drawRoute(c, rm, Color.WHITE, 7f, glow = false)
            endMarks(c, rm, 9f, 0xFF22C55E.toInt(), 0xFFF97316.toInt())
        }
    } else {
        c.drawRect(win, Paint().apply { shader = LinearGradient(win.left, win.top, win.right, win.bottom, 0xFF1F4E5F.toInt(), 0xFF0B1F2A.toInt(), Shader.TileMode.CLAMP) })
        if (hasRoute(d)) {
            val rm = RouteMap(d.route, RectF(win.left + 70f, win.top + 70f, win.right - 70f, win.bottom - 70f))
            drawRoute(c, rm, 0xFF7DF9C5.toInt(), 11f, core = Color.WHITE)
            endMarks(c, rm, 14f, 0xFF22C55E.toInt(), 0xFFF97316.toInt())
            stopMarks(c, rm, d.stops, 16f, 0xFFFACC15.toInt(), 0xFF111111.toInt())
        }
    }
    // keterangan di bawah foto (gaya tulisan tangan = serif miring)
    var cy = win.bottom + 78f
    fitText(c, d.title, l + 44f, cy, pt(0xFF2B2B2B.toInt(), 66f, true, face = Typeface.SERIF, italic = true), fw - 88f)
    cy += 52f
    if (d.sub.isNotEmpty()) { c.drawText(ellip(d.sub, pt(0xFF555555.toInt(), 28f), fw - 88f), l + 44f, cy, pt(0xFF555555.toInt(), 28f, face = Typeface.SERIF, italic = true)); cy += 56f }
    val line = d.stats.joinToString("  \u2022  ") { it.value }
    if (cy + 40f < t + fh - 20f) fitText(c, line, l + 44f, cy + 6f, pt(0xFF2B2B2B.toInt(), 34f, true), fw - 88f)
    if (d.dest.isNotEmpty() && cy + 96f < t + fh - 12f) fitText(c, "\u2192 " + d.dest, l + 44f, cy + 62f, pt(0xFF555555.toInt(), 30f, false, face = Typeface.SERIF, italic = true), fw - 88f)
    c.restore()
    // selotip
    c.save(); c.rotate(-20f, l + 40f, t + 10f); c.drawRect(l - 20f, t - 6f, l + 130f, t + 44f, fill(0xFFE8D9A8.toInt(), 190)); c.restore()
    c.save(); c.rotate(18f, l + fw - 40f, t + 10f); c.drawRect(l + fw - 130f, t - 8f, l + fw + 20f, t + 42f, fill(0xFFE8D9A8.toInt(), 190)); c.restore()
    return 0xFF3A2F20.toInt()
}

// ============================================================================ 11. Tiket / boarding pass
internal fun ticket(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    val bgTop = 0xFF111827.toInt(); val accent = 0xFFFB923C.toInt(); val ink = 0xFF1F2937.toInt()
    c.drawRect(0f, 0f, W, H, Paint().apply { shader = LinearGradient(0f, 0f, 0f, H, bgTop, 0xFF0B1020.toInt(), Shader.TileMode.CLAMP) })
    if (photo != null) { cover(c, w, h, photo); c.drawRect(0f, 0f, W, H, fill(bgTop, 205)) }
    val tl = 54f; val tr = W - 54f; val tt = 90f; val tb = H - FOOT - 24f
    val perf = tb - 330f  // garis sobekan
    // badan tiket dengan takik di sisi
    val body = Path().apply { addRoundRect(RectF(tl, tt, tr, tb), 40f, 40f, Path.Direction.CW) }
    c.drawPath(body, fill(0xFFFAF7F0.toInt()))
    val bgP = fill(0xFF0E1424.toInt())
    c.drawCircle(tl, perf, 30f, bgP); c.drawCircle(tr, perf, 30f, bgP)
    // header
    c.save(); c.clipPath(Path().apply { addRoundRect(RectF(tl, tt, tr, tb), 40f, 40f, Path.Direction.CW) })
    c.drawRect(tl, tt, tr, tt + 190f, fill(accent))
    c.restore()
    c.drawText("BOARDING PASS  \u2022  MYTURING", tl + 44f, tt + 58f, pt(0xFF1F2937.toInt(), 24f, true, spacing = 0.16f))
    fitText(c, d.title.uppercase(), tl + 44f, tt + 144f, pt(Color.WHITE, 74f, true).apply { setShadowLayer(4f, 0f, 2f, 0x55000000) }, tr - tl - 88f)
    // kolom info
    var y = tt + 250f
    fun field(label: String, value: String, x: Float, maxW: Float) {
        c.drawText(label, x, y, pt(0xFF9CA3AF.toInt(), 21f, false, spacing = 0.14f))
        fitText(c, value, x, y + 50f, pt(ink, 42f, true), maxW)
    }
    val half = (tr - tl - 88f) / 2f
    field("RIDER", d.rider.ifBlank { "-" }, tl + 44f, half - 20f)
    field("TANGGAL", d.date ?: "-", tl + 44f + half, half - 20f)
    y += 110f
    if (d.dest.isNotEmpty()) { field("TUJUAN", d.dest, tl + 44f, tr - tl - 88f); y += 110f }
    // peta mini
    val map = RectF(tl + 44f, y - 10f, tr - 44f, perf - 36f)
    if (map.height() > 150f) {
        c.drawRoundRect(map, 24f, 24f, fill(0xFFEDE9DD.toInt()))
        c.drawRoundRect(map, 24f, 24f, stroke(0xFFD6CFBD.toInt(), 3f))
        if (hasRoute(d)) {
            val rm = RouteMap(d.route, RectF(map.left + 44f, map.top + 30f, map.right - 44f, map.bottom - 30f))
            val path = rm.path()
            c.drawPath(path, stroke(accent, 9f)); c.drawPath(path, stroke(ink, 3f).apply { pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f) })
            endMarks(c, rm, 12f, 0xFF16A34A.toInt(), 0xFFDC2626.toInt(), Color.WHITE)
            stopMarks(c, rm, d.stops, 14f, ink, Color.WHITE, Color.WHITE)
        }
    }
    // garis sobekan putus-putus
    c.drawLine(tl + 40f, perf, tr - 40f, perf, stroke(0xFF9CA3AF.toInt(), 4f, 255, false).apply { pathEffect = DashPathEffect(floatArrayOf(16f, 12f), 0f) })
    // stub: statistik + barcode
    val cols = min(4, max(1, d.stats.size))
    val sw = (tr - tl - 88f) / cols
    d.stats.take(4).forEachIndexed { i, s ->
        val x = tl + 44f + i * sw
        c.drawText(s.label.uppercase().take(14), x, perf + 62f, pt(0xFF9CA3AF.toInt(), 19f, false, spacing = 0.1f))
        fitText(c, s.value, x, perf + 114f, pt(ink, 38f, true), sw - 14f)
    }
    // barcode dari angka (deterministik)
    val seed = (d.stats.joinToString("") { it.value } + d.title).fold(7) { a, ch -> a * 31 + ch.code }
    var bx = tl + 44f; var k = 0
    val barTop = perf + 160f; val barBot = tb - 44f
    while (bx < tr - 44f && barBot - barTop > 30f) {
        val v = ((seed ushr (k % 24)) and 7) + 1
        val bw = v * 2.5f
        if (k % 2 == 0) c.drawRect(bx, barTop, min(bx + bw, tr - 44f), barBot, fill(ink))
        bx += bw + 3f; k++
    }
    return Color.WHITE
}

// ============================================================================ 12. Speedometer
internal fun speedometer(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    c.drawRect(0f, 0f, W, H, fill(0xFF0B0F16.toInt()))
    if (photo != null) { cover(c, w, h, photo); c.drawRect(0f, 0f, W, H, fill(0xFF0B0F16.toInt(), 215)) }
    fitText(c, d.title.uppercase(), W / 2, 134f, pt(Color.WHITE, 62f, true, Paint.Align.CENTER, 0.04f), W - 130f)
    if (d.sub.isNotEmpty()) c.drawText(ellip(d.sub, pt(Color.WHITE, 28f), W - 130f), W / 2, 184f, pt(0xFF9AA4B2.toInt(), 28f, align = Paint.Align.CENTER))

    val scaleMax = max(120, ((max(d.maxKmh, d.avgKmh) * 1.15f / 20f).toInt() + 1) * 20)
    val k = if (H > 1500f) 1.3f else 1f
    val r = 250f * k
    val cx = W / 2; val cy = 560f * k + (if (H > 1500f) 30f else 0f)
    val start = 150f; val sweep = 240f
    val oval = RectF(cx - r, cy - r, cx + r, cy + r)
    val track = 38f
    c.drawArc(oval, start, sweep, false, stroke(0xFF1E2633.toInt(), track).apply { strokeCap = Paint.Cap.BUTT })
    // busur nilai (rata-rata) hijau -> kuning -> merah menurut posisi
    fun frac(v: Int) = (v.toFloat() / scaleMax).coerceIn(0f, 1f)
    val segs = 60
    for (i in 0 until segs) {
        val f0 = i / segs.toFloat(); val f1 = (i + 1) / segs.toFloat()
        if (f0 >= frac(d.avgKmh)) break
        val col = when { f0 < 0.55f -> 0xFF22C55E.toInt(); f0 < 0.8f -> 0xFFFACC15.toInt(); else -> 0xFFEF4444.toInt() }
        c.drawArc(oval, start + f0 * sweep, (min(f1, frac(d.avgKmh)) - f0) * sweep + 0.6f, false, stroke(col, track).apply { strokeCap = Paint.Cap.BUTT })
    }
    // tik dan angka
    var v = 0
    while (v <= scaleMax) {
        val ang = start + frac(v) * sweep
        val (x0, y0) = polar(cx, cy, r + 30f, ang.toDouble()); val (x1, y1) = polar(cx, cy, r + 48f, ang.toDouble())
        c.drawLine(x0, y0, x1, y1, stroke(0xFFCBD5E1.toInt(), 5f))
        val (tx, ty) = polar(cx, cy, r + 84f, ang.toDouble())
        c.drawText("$v", tx, ty + 10f, pt(0xFF9AA4B2.toInt(), 26f, true, Paint.Align.CENTER))
        v += 20
    }
    // jarum kecepatan maksimum
    val na = start + frac(d.maxKmh) * sweep
    val (nx, ny) = polar(cx, cy, r - 8f, na.toDouble()); val (bx0, by0) = polar(cx, cy, r - 96f, na.toDouble())
    c.drawLine(bx0, by0, nx, ny, stroke(0xFFEF4444.toInt(), 11f))
    c.drawCircle(nx, ny, 15f, fill(0xFFEF4444.toInt())); c.drawCircle(nx, ny, 15f, stroke(Color.WHITE, 4f))
    // angka tengah
    val avg = d.v(StatKey.AVG) ?: ""
    fitText(c, if (d.avgKmh > 0) "${d.avgKmh}" else avg, cx, cy + 36f * k, pt(Color.WHITE, 150f * k, true, Paint.Align.CENTER), r * 1.1f)
    c.drawText("KM/J  RATA-RATA", cx, cy + 82f * k, pt(0xFF9AA4B2.toInt(), 25f, false, Paint.Align.CENTER, 0.18f))
    if (d.maxKmh > 0) c.drawText("MAKS ${d.maxKmh} KM/J", cx, cy + 126f * k, pt(0xFFEF4444.toInt(), 28f, true, Paint.Align.CENTER, 0.08f))
    // rute kecil di bukaan bawah gauge
    val routeBottom = cy + r * 0.5f + track / 2f
    if (hasRoute(d)) {
        val rm = RouteMap(d.route, RectF(cx - 110f, cy + 150f * k, cx + 110f, routeBottom + 90f))
        drawRoute(c, rm, 0xFF38BDF8.toInt(), 6f, glow = false)
        endMarks(c, rm, 8f, 0xFF22C55E.toInt(), 0xFFF97316.toInt())
    }
    // ubin
    val tiles = d.stats.filter { it.key != StatKey.AVG && it.key != StatKey.MAX }
    val top = routeBottom + 120f
    val destH = if (d.dest.isNotEmpty()) 110f else 0f
    val avail = H - FOOT - destH - top
    val rows = max(1, (tiles.size + 1) / 2)
    val th = min(130f, (avail - 12f * (rows - 1)) / rows)
    val tw = (W - 128f - 20f) / 2f
    if (th >= 96f) tiles.forEachIndexed { n, s ->
        val l = 64f + (n % 2) * (tw + 20f); val t = top + (n / 2) * (th + 12f)
        c.drawRoundRect(RectF(l, t, l + tw, t + th), 20f, 20f, fill(0xFF161D29.toInt()))
        c.drawText(s.label.uppercase(), l + 24f, t + 34f, pt(0xFF9AA4B2.toInt(), 21f, false, spacing = 0.12f))
        fitText(c, s.value, l + 24f, t + th - 24f, pt(Color.WHITE, 50f, true), tw - 48f)
    }
    if (d.dest.isNotEmpty()) {
        c.drawText("TUJUAN", 64f, H - FOOT - 70f, pt(0xFF9AA4B2.toInt(), 21f, false, spacing = 0.14f))
        fitText(c, d.dest, 64f, H - FOOT - 22f, pt(Color.WHITE, 42f, true), W - 128f)
    }
    return Color.WHITE
}

// ============================================================================ 13. HUD
internal fun hud(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    val g = 0xFF00FFA3.toInt(); val dim = 0xFF0B7A55.toInt(); val mono = Typeface.MONOSPACE
    c.drawRect(0f, 0f, W, H, fill(0xFF020A07.toInt()))
    if (photo != null) { cover(c, w, h, photo); c.drawRect(0f, 0f, W, H, fill(0xFF020A07.toInt(), 215)) }
    var y = 0f; while (y < H) { c.drawLine(0f, y, W, y, stroke(g, 2f, 14, false)); y += 6f }
    // sudut siku
    fun bracket(x: Float, yy: Float, sx: Float, sy: Float) {
        c.drawLine(x, yy, x + sx * 70f, yy, stroke(g, 6f, 255, false)); c.drawLine(x, yy, x, yy + sy * 70f, stroke(g, 6f, 255, false))
    }
    bracket(44f, 44f, 1f, 1f); bracket(W - 44f, 44f, -1f, 1f); bracket(44f, H - 112f, 1f, -1f); bracket(W - 44f, H - 112f, -1f, -1f)
    c.drawText("SYS//TRIP.LOG  v1.0", 84f, 104f, pt(dim, 24f, false, face = mono, spacing = 0.1f))
    fitText(c, "> " + d.title.uppercase(), 84f, 176f, pt(g, 64f, true, face = mono).apply { setShadowLayer(14f, 0f, 0f, g) }, W - 168f)
    if (d.sub.isNotEmpty()) c.drawText(ellip(d.sub, pt(g, 26f, face = mono), W - 168f), 84f, 222f, pt(g, 26f, false, face = mono, alpha = 190))

    // tata letak vertikal: telemetri mendapat tinggi tetap, radar memakai sisa ruang
    val rowH = 60f
    val destBlock = if (d.dest.isNotEmpty()) 150f else 40f
    val telemetryTop = H - FOOT - destBlock - d.stats.size * rowH + 36f
    val rad = ((telemetryTop - 60f - 270f) / 2f).coerceIn(120f, 300f)
    val cx = W / 2; val cy = 270f + rad
    for (k in 1..4) c.drawCircle(cx, cy, rad * k / 4f, stroke(g, 2.5f, if (k == 4) 220 else 90, false))
    c.drawLine(cx - rad, cy, cx + rad, cy, stroke(g, 2f, 90, false)); c.drawLine(cx, cy - rad, cx, cy + rad, stroke(g, 2f, 90, false))
    if (hasRoute(d)) {
        val rm = RouteMap(d.route, RectF(cx - rad * 0.8f, cy - rad * 0.8f, cx + rad * 0.8f, cy + rad * 0.8f))
        drawRoute(c, rm, g, 8f, core = Color.WHITE)
        endMarks(c, rm, 11f, 0xFF39FF14.toInt(), 0xFFFF3B3B.toInt(), 0xFF020A07.toInt())
        stopMarks(c, rm, d.stops, 14f, 0xFFFFE066.toInt(), 0xFF020A07.toInt(), 0xFF020A07.toInt())
    }
    // telemetri
    var ty = telemetryTop
    val lp = pt(dim, 30f, false, face = mono); val vp = pt(g, 40f, true, Paint.Align.RIGHT, face = mono)
    for (s in d.stats) {
        val lab = s.label.uppercase()
        c.drawText(lab, 84f, ty, lp)
        c.drawText(ellip(s.value, vp, 440f), W - 84f, ty, vp)
        val lw = lp.measureText(lab); val vw = min(vp.measureText(s.value), 440f)
        c.drawLine(84f + lw + 16f, ty - 8f, W - 84f - vw - 16f, ty - 8f, stroke(dim, 2.5f, 200, false).apply { pathEffect = DashPathEffect(floatArrayOf(4f, 8f), 0f) })
        ty += rowH
    }
    if (d.dest.isNotEmpty()) {
        c.drawText("WPT.FINAL", 84f, H - FOOT - 62f, pt(dim, 24f, false, face = mono, spacing = 0.1f))
        fitText(c, "> " + d.dest, 84f, H - FOOT - 14f, pt(g, 42f, true, face = mono).apply { setShadowLayer(10f, 0f, 0f, g) }, W - 168f)
    }
    return g
}
