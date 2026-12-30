package com.turing.rider.ui.poster

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val FOOT = PosterStyles.FOOT

// ============================================================================ 3. MotoGP
internal fun motoGp(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    val red = 0xFFE10600.toInt()
    c.drawRect(0f, 0f, W, H, fill(0xFF0A0A0C.toInt()))
    if (photo != null) { cover(c, w, h, photo); c.drawRect(0f, 0f, W, H, fill(0xFF000000.toInt(), 170)) }
    // serat karbon: garis diagonal tipis
    val lines = stroke(Color.WHITE, 2f, 10, false)
    var x = -H
    while (x < W) { c.drawLine(x, H, x + H, 0f, lines); x += 22f }

    // pita merah miring untuk judul
    val band = Path().apply { moveTo(0f, 70f); lineTo(W - 110f, 70f); lineTo(W - 190f, 228f); lineTo(0f, 228f); close() }
    c.drawPath(band, fill(red))
    c.drawPath(Path().apply { moveTo(W - 100f, 70f); lineTo(W, 70f); lineTo(W - 80f, 228f); lineTo(W - 180f, 228f); close() }, fill(Color.WHITE, 235))
    val tp = pt(Color.WHITE, 78f, true, spacing = 0.02f, italic = true)
    fitText(c, d.title.uppercase(), 56f, 172f, tp, W - 330f)
    if (d.sub.isNotEmpty()) c.drawText(ellip(d.sub, pt(Color.WHITE, 30f), W - 112f), 56f, 276f, pt(0xFFB8B8C0.toInt(), 30f, italic = true))

    // strip bendera catur
    val sq = 34f
    var cx = 0f; var i = 0
    while (cx < W) { c.drawRect(cx, 312f, cx + sq, 312f + sq / 2, fill(if (i % 2 == 0) Color.WHITE else 0xFF111111.toInt(), 235)); c.drawRect(cx, 312f + sq / 2, cx + sq, 312f + sq, fill(if (i % 2 == 0) 0xFF111111.toInt() else Color.WHITE, 235)); cx += sq; i++ }

    // papan waktu (timing board)
    val cells = d.stats
    val cols = 2
    val rows = (cells.size + 1) / 2
    val cellH = 128f
    val destH = if (d.dest.isNotEmpty()) 120f else 0f
    val boardBottom = H - FOOT - destH
    val boardTop = boardBottom - rows * (cellH + 12f)
    if (hasRoute(d)) {
        val box = RectF(90f, 392f, W - 90f, boardTop - 24f)
        if (box.height() > 160f) {
            val rm = RouteMap(d.route, box)
            drawRoute(c, rm, red, 12f, core = Color.WHITE)
            endMarks(c, rm, 15f, 0xFF22C55E.toInt(), 0xFFFACC15.toInt())
            stopMarks(c, rm, d.stops, 17f, 0xFFFACC15.toInt(), 0xFF111111.toInt())
        }
    }
    val cw = (W - 112f - 16f) / cols
    cells.forEachIndexed { n, s ->
        val col = n % cols; val row = n / cols
        val l = 56f + col * (cw + 16f)
        val t = boardTop + row * (cellH + 12f)
        c.drawRect(l, t, l + cw, t + cellH, fill(0xFF1A1A1F.toInt()))
        val badge = Path().apply { moveTo(l, t); lineTo(l + 76f, t); lineTo(l + 52f, t + cellH); lineTo(l, t + cellH); close() }
        c.drawPath(badge, fill(if (n == 0) red else 0xFF2A2A31.toInt()))
        c.drawText("${n + 1}", l + 24f, t + 82f, pt(Color.WHITE, 54f, true, italic = true))
        c.drawText(s.label.uppercase(), l + 96f, t + 40f, pt(0xFF9A9AA6.toInt(), 22f, spacing = 0.1f))
        fitText(c, s.value, l + 96f, t + 100f, pt(Color.WHITE, 60f, true, italic = true), cw - 112f)
    }
    if (d.dest.isNotEmpty()) {
        val y = boardBottom + 28f
        c.drawRect(56f, y, 66f, y + 84f, fill(red))
        c.drawText("TUJUAN", 88f, y + 30f, pt(0xFF9A9AA6.toInt(), 22f, spacing = 0.14f))
        fitText(c, d.dest, 88f, y + 80f, pt(Color.WHITE, 46f, true, italic = true), W - 150f)
    }
    return Color.WHITE
}

// ============================================================================ 4. Neon
internal fun neon(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    val pink = 0xFFFF2BD6.toInt(); val cyan = 0xFF22E5FF.toInt()
    val bg = fill(0xFF000000.toInt()).apply { shader = LinearGradient(0f, 0f, 0f, H, 0xFF12052E.toInt(), 0xFF05020F.toInt(), Shader.TileMode.CLAMP) }
    c.drawRect(0f, 0f, W, H, bg)
    if (photo != null) { cover(c, w, h, photo); c.drawRect(0f, 0f, W, H, fill(0xFF0A0220.toInt(), 200)) }
    // grid samar
    val grid = stroke(cyan, 1.5f, 22, false)
    var gx = 0f; while (gx <= W) { c.drawLine(gx, 0f, gx, H, grid); gx += 60f }
    var gy = 0f; while (gy <= H) { c.drawLine(0f, gy, W, gy, grid); gy += 60f }

    fun neonRect(r: RectF, col: Int, sw: Float, rad: Float) {
        c.drawRoundRect(r, rad, rad, stroke(col, sw * 5f, 22))
        c.drawRoundRect(r, rad, rad, stroke(col, sw * 2.6f, 55))
        c.drawRoundRect(r, rad, rad, stroke(col, sw))
        c.drawRoundRect(r, rad, rad, stroke(Color.WHITE, sw * 0.35f, 200))
    }
    neonRect(RectF(34f, 34f, W - 34f, H - 34f), pink, 6f, 40f)

    fun neonText(s: String, x: Float, y: Float, size: Float, col: Int, align: Paint.Align, maxW: Float) {
        val glow = pt(col, size, true, align, 0.04f).apply { setShadowLayer(26f, 0f, 0f, col) }
        fitText(c, s.uppercase(), x, y, glow, maxW)
    }
    neonText(d.title, W / 2, 170f, 84f, cyan, Paint.Align.CENTER, W - 160f)
    if (d.sub.isNotEmpty()) c.drawText(ellip(d.sub, pt(Color.WHITE, 30f), W - 140f), W / 2, 226f, pt(0xFFE8D5FF.toInt(), 30f, align = Paint.Align.CENTER, alpha = 220))

    val cells = d.stats
    val rows = (cells.size + 1) / 2
    val destH = if (d.dest.isNotEmpty()) 150f else 20f
    val cellH = 150f
    val gridTop = H - FOOT - destH - rows * (cellH + 18f)
    if (hasRoute(d)) {
        val box = RectF(110f, 290f, W - 110f, gridTop - 30f)
        if (box.height() > 180f) {
            val rm = RouteMap(d.route, box)
            drawRoute(c, rm, cyan, 11f, core = Color.WHITE)
            endMarks(c, rm, 15f, 0xFF39FF14.toInt(), pink)
            stopMarks(c, rm, d.stops, 16f, pink, Color.WHITE, cyan)
        }
    }
    val cw = (W - 144f - 24f) / 2f
    cells.forEachIndexed { n, s ->
        val l = 72f + (n % 2) * (cw + 24f)
        val t = gridTop + (n / 2) * (cellH + 18f)
        val col = if ((n + n / 2) % 2 == 0) pink else cyan
        neonRect(RectF(l, t, l + cw, t + cellH), col, 4f, 26f)
        c.drawText(s.label.uppercase(), l + 28f, t + 46f, pt(col, 23f, false, spacing = 0.14f))
        fitText(c, s.value, l + 28f, t + 118f, pt(Color.WHITE, 66f, true).apply { setShadowLayer(18f, 0f, 0f, col) }, cw - 56f)
    }
    if (d.dest.isNotEmpty()) {
        c.drawText("TUJUAN", W / 2, H - FOOT - 84f, pt(pink, 22f, false, Paint.Align.CENTER, 0.2f))
        neonText(d.dest, W / 2, H - FOOT - 28f, 46f, Color.WHITE, Paint.Align.CENTER, W - 170f)
    }
    return Color.WHITE
}

// ============================================================================ 5. Retro Sunset
internal fun retroSunset(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    val horizon = H * 0.60f
    val sky = Paint().apply { shader = LinearGradient(0f, 0f, 0f, horizon, intArrayOf(0xFF1A0536.toInt(), 0xFF7B1FA2.toInt(), 0xFFFF4F9A.toInt(), 0xFFFFB347.toInt()), floatArrayOf(0f, 0.45f, 0.78f, 1f), Shader.TileMode.CLAMP) }
    c.drawRect(0f, 0f, W, horizon, sky)
    if (photo != null) { c.save(); c.clipRect(0f, 0f, W, horizon); cover(c, w, h, photo); c.drawRect(0f, 0f, W, horizon, fill(0xFF2A0A4A.toInt(), 170)); c.restore() }
    // matahari bergaris
    val cx = W / 2; val cy = horizon - 250f; val r = 330f
    val sun = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(0f, cy - r, 0f, cy + r, 0xFFFFF176.toInt(), 0xFFFF3D8B.toInt(), Shader.TileMode.CLAMP) }
    c.save()
    c.clipRect(0f, 0f, W, horizon)
    c.drawCircle(cx, cy, r, sun)
    var by = cy + 20f; var bh = 8f
    while (by < horizon) { c.drawRect(cx - r - 4f, by, cx + r + 4f, by + bh, Paint().apply { shader = sky.shader }); by += bh + 26f; bh += 5f }
    c.restore()
    // lantai grid perspektif
    c.drawRect(0f, horizon, W, H, fill(0xFF14012B.toInt()))
    val gl = stroke(0xFFFF2BD6.toInt(), 3f, 170, false)
    var k = -14
    while (k <= 14) { c.drawLine(cx + k * 40f, horizon, cx + k * 190f, H, gl); k++ }
    var gy = horizon; var step = 14f
    while (gy < H) { c.drawLine(0f, gy, W, gy, gl); gy += step; step *= 1.32f }
    c.drawLine(0f, horizon, W, horizon, stroke(0xFFFFB347.toInt(), 5f))

    val title = pt(Color.WHITE, 88f, true, align = Paint.Align.CENTER, spacing = 0.02f, italic = true)
    val outline = pt(0xFF22E5FF.toInt(), 88f, true, align = Paint.Align.CENTER, spacing = 0.02f, italic = true).apply { style = Paint.Style.STROKE; strokeWidth = 9f; strokeJoin = Paint.Join.ROUND }
    val t = d.title.uppercase(); val tw = W - 130f
    while (title.measureText(t) > tw && title.textSize > 44f) { title.textSize -= 3f; outline.textSize = title.textSize }
    c.drawText(ellip(t, title, tw), W / 2, 150f, outline)
    c.drawText(ellip(t, title, tw), W / 2, 150f, title)
    if (d.sub.isNotEmpty()) c.drawText(ellip(d.sub, pt(Color.WHITE, 30f), W - 120f), W / 2, 206f, pt(0xFFFFE0F0.toInt(), 30f, align = Paint.Align.CENTER))

    // panel statistik di lantai (dihitung dulu agar rute tidak tertimpa)
    val rows = (d.stats.size + 1) / 2
    val panelH = rows * 112f + 48f + (if (d.dest.isNotEmpty()) 92f else 0f)
    val panel = RectF(48f, H - FOOT - panelH, W - 48f, H - FOOT)
    if (hasRoute(d)) {
        val box = RectF(120f, 250f, W - 120f, min(horizon - 40f, panel.top - 36f))
        if (box.height() > 160f) {
            val rm = RouteMap(d.route, box)
            drawRoute(c, rm, 0xFFFFF59D.toInt(), 11f, core = Color.WHITE)
            endMarks(c, rm, 15f, 0xFF39FF14.toInt(), 0xFFFF2BD6.toInt())
            stopMarks(c, rm, d.stops, 16f, 0xFF22E5FF.toInt(), 0xFF14012B.toInt())
        }
    }
    val hasPanel = d.stats.isNotEmpty() || d.dest.isNotEmpty()
    if (hasPanel) {
        c.drawRoundRect(panel, 36f, 36f, fill(0xFF14012B.toInt(), 215))
        c.drawRoundRect(panel, 36f, 36f, stroke(0xFFFF2BD6.toInt(), 4f))
    }
    val cw = (panel.width() - 80f) / 2f
    d.stats.forEachIndexed { n, s ->
        val x = panel.left + 40f + (n % 2) * cw
        val y = panel.top + 30f + (n / 2) * 112f
        c.drawText(s.label.uppercase(), x, y + 28f, pt(0xFFFFB347.toInt(), 22f, spacing = 0.14f))
        fitText(c, s.value, x, y + 90f, pt(Color.WHITE, 58f, true, italic = true), cw - 24f)
    }
    if (d.dest.isNotEmpty()) {
        val y = panel.bottom - 64f
        c.drawText("TUJUAN", panel.left + 40f, y - 8f, pt(0xFFFFB347.toInt(), 20f, spacing = 0.14f))
        fitText(c, d.dest, panel.left + 40f, y + 36f, pt(Color.WHITE, 40f, true), panel.width() - 80f)
    }
    return Color.WHITE
}

// ============================================================================ 6. Blueprint
internal fun blueprint(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    val line = 0xFFE3F2FF.toInt()
    c.drawRect(0f, 0f, W, H, fill(0xFF0E4A82.toInt()))
    if (photo != null) { cover(c, w, h, photo); c.drawRect(0f, 0f, W, H, fill(0xFF0E4A82.toInt(), 215)) }
    val minor = stroke(line, 1.5f, 34, false); val major = stroke(line, 2.2f, 70, false)
    var gx = 0f; var n = 0
    while (gx <= W) { c.drawLine(gx, 0f, gx, H, if (n % 5 == 0) major else minor); gx += 36f; n++ }
    var gy = 0f; n = 0
    while (gy <= H) { c.drawLine(0f, gy, W, gy, if (n % 5 == 0) major else minor); gy += 36f; n++ }
    c.drawRect(40f, 40f, W - 40f, H - 40f, stroke(line, 3f, 230, false))
    c.drawRect(54f, 54f, W - 54f, H - 54f, stroke(line, 1.6f, 160, false))

    val mono = Typeface.MONOSPACE
    fitText(c, d.title.uppercase(), 84f, 150f, pt(Color.WHITE, 66f, true, face = mono), W - 168f)
    c.drawText("MYTURING // TRIP DRAWING", 84f, 196f, pt(line, 24f, false, face = mono, spacing = 0.12f, alpha = 200))
    if (d.sub.isNotEmpty()) c.drawText(ellip(d.sub, pt(line, 26f, face = mono), W - 168f), 84f, 238f, pt(line, 26f, false, face = mono, alpha = 220))

    // blok judul (tabel statistik) di kanan-bawah
    val rows = d.stats.size + (if (d.dest.isNotEmpty()) 1 else 0)
    val rowH = 64f
    val tw = 560f
    val tb = RectF(W - 84f - tw, H - FOOT - 24f - rows * rowH - 52f, W - 84f, H - FOOT - 24f)
    if (rows > 0) {
        c.drawRect(tb, fill(0xFF0E4A82.toInt()))
        c.drawRect(tb, stroke(line, 3f, 240, false))
        c.drawRect(tb.left, tb.top, tb.right, tb.top + 52f, fill(line, 235))
        c.drawText("DATA PERJALANAN", tb.left + 18f, tb.top + 37f, pt(0xFF0E4A82.toInt(), 26f, true, face = mono, spacing = 0.1f))
    }
    var y = tb.top + 52f
    for (s in d.stats) {
        c.drawLine(tb.left, y, tb.right, y, stroke(line, 1.6f, 200, false))
        c.drawText(s.label.uppercase(), tb.left + 18f, y + 41f, pt(line, 22f, false, face = mono, alpha = 210))
        c.drawText(ellip(s.value, pt(Color.WHITE, 34f, true, Paint.Align.RIGHT, face = mono), tw * 0.5f), tb.right - 18f, y + 43f, pt(Color.WHITE, 34f, true, Paint.Align.RIGHT, face = mono))
        y += rowH
    }
    if (d.dest.isNotEmpty()) {
        c.drawLine(tb.left, y, tb.right, y, stroke(line, 1.6f, 200, false))
        c.drawText("TUJUAN", tb.left + 18f, y + 41f, pt(line, 22f, false, face = mono, alpha = 210))
        c.drawText(ellip(d.dest.uppercase(), pt(Color.WHITE, 28f, true, Paint.Align.RIGHT, face = mono), tw * 0.62f), tb.right - 18f, y + 42f, pt(Color.WHITE, 28f, true, Paint.Align.RIGHT, face = mono))
    }
    // rute + penanda A/B + garis dimensi
    if (hasRoute(d)) {
        val box = RectF(110f, 300f, W - 110f, tb.top - 100f)
        if (box.height() > 200f) {
            val rm = RouteMap(d.route, box)
            val path = rm.path()
            c.drawPath(path, stroke(Color.WHITE, 7f).apply { pathEffect = DashPathEffect(floatArrayOf(26f, 16f), 0f) })
            fun marker(p: Pair<Double, Double>, label: String) {
                val x = rm.x(p); val yy = rm.y(p)
                c.drawCircle(x, yy, 22f, stroke(Color.WHITE, 4f)); c.drawLine(x - 34f, yy, x + 34f, yy, stroke(Color.WHITE, 3f)); c.drawLine(x, yy - 34f, x, yy + 34f, stroke(Color.WHITE, 3f))
                c.drawText(label, x + 30f, yy - 28f, pt(Color.WHITE, 36f, true, face = mono))
            }
            marker(d.route.first(), "A"); marker(d.route.last(), "B")
            d.stops.forEachIndexed { i, s ->
                val x = rm.x(s); val yy = rm.y(s)
                c.drawRect(x - 14f, yy - 14f, x + 14f, yy + 14f, stroke(0xFFFFE082.toInt(), 4f))
                c.drawText("S${i + 1}", x + 20f, yy + 40f, pt(0xFFFFE082.toInt(), 26f, true, face = mono))
            }
            d.v(StatKey.DIST)?.let { dist ->
                val dy = box.bottom + 38f
                c.drawLine(box.left, dy, box.right, dy, stroke(line, 2.5f, 230, false))
                c.drawLine(box.left, dy - 14f, box.left, dy + 14f, stroke(line, 2.5f, 230, false)); c.drawLine(box.right, dy - 14f, box.right, dy + 14f, stroke(line, 2.5f, 230, false))
                val tx = (box.left + box.right) / 2
                c.drawRect(tx - 120f, dy - 22f, tx + 120f, dy + 22f, fill(0xFF0E4A82.toInt()))
                c.drawText(dist, tx, dy + 11f, pt(Color.WHITE, 32f, true, Paint.Align.CENTER, face = mono))
            }
        }
    }
    return Color.WHITE
}

// ============================================================================ 7. Topografi
internal fun topo(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    val ink = 0xFF3E2C1C.toInt()
    c.drawRect(0f, 0f, W, H, fill(0xFFEFE8D3.toInt()))
    if (photo != null) { cover(c, w, h, photo); c.drawRect(0f, 0f, W, H, fill(0xFFEFE8D3.toInt(), 205)) }
    fun hill(cx: Float, cy: Float, base: Float, seed: Double) {
        for (k in 1..22) {
            val path = Path()
            val r0 = base + k * 46f
            for (s in 0..120) {
                val th = s / 120.0 * 2 * PI
                val rr = r0 * (1f + 0.16f * wave(th * 1.5, seed + k * 0.11).toFloat())
                val x = cx + (rr * cos(th)).toFloat(); val y = cy + (rr * 0.82f * sin(th)).toFloat()
                if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            c.drawPath(path, stroke(0xFF9C7A4D.toInt(), if (k % 5 == 0) 3.6f else 1.8f, if (k % 5 == 0) 200 else 130, false))
        }
    }
    hill(W * 0.22f, H * 0.28f, 10f, 0.7)
    hill(W * 0.82f, H * 0.66f, 20f, 2.9)
    // panel judul
    c.drawRect(0f, 0f, W, 250f, fill(0xFFEFE8D3.toInt(), 235))
    c.drawLine(0f, 250f, W, 250f, stroke(ink, 4f, 255, false))
    fitText(c, d.title, 64f, 140f, pt(ink, 78f, true, face = Typeface.SERIF), W - 330f)
    if (d.sub.isNotEmpty()) c.drawText(ellip(d.sub, pt(ink, 30f), W - 330f), 64f, 200f, pt(ink, 30f, false, face = Typeface.SERIF, italic = true, alpha = 210))
    // kompas
    val cx = W - 130f; val cy = 125f
    c.drawCircle(cx, cy, 70f, stroke(ink, 4f)); c.drawCircle(cx, cy, 56f, stroke(ink, 1.5f))
    c.drawPath(Path().apply { moveTo(cx, cy - 64f); lineTo(cx + 15f, cy + 8f); lineTo(cx, cy - 4f); lineTo(cx - 15f, cy + 8f); close() }, fill(0xFFB3261E.toInt()))
    c.drawPath(Path().apply { moveTo(cx, cy + 64f); lineTo(cx + 15f, cy - 8f); lineTo(cx, cy + 4f); lineTo(cx - 15f, cy - 8f); close() }, fill(ink))
    c.drawText("U", cx, cy - 80f, pt(ink, 26f, true, Paint.Align.CENTER))

    val rows = (d.stats.size + 1) / 2
    val destH = if (d.dest.isNotEmpty()) 130f else 0f
    val gridTop = H - FOOT - destH - rows * 126f - 20f
    if (hasRoute(d)) {
        val box = RectF(100f, 300f, W - 100f, gridTop - 30f)
        if (box.height() > 180f) {
            val rm = RouteMap(d.route, box)
            val path = rm.path()
            c.drawPath(path, stroke(Color.WHITE, 17f, 235)); c.drawPath(path, stroke(0xFFB3261E.toInt(), 9f))
            endMarks(c, rm, 15f, 0xFF2E7D32.toInt(), 0xFFB3261E.toInt(), ink)
            stopMarks(c, rm, d.stops, 16f, 0xFFF9A825.toInt(), ink, ink)
        }
    }
    val cw = (W - 128f - 20f) / 2f
    d.stats.forEachIndexed { n, s ->
        val l = 64f + (n % 2) * (cw + 20f); val t = gridTop + (n / 2) * 126f
        val r = RectF(l, t, l + cw, t + 108f)
        c.drawRoundRect(r, 18f, 18f, fill(Color.WHITE, 235)); c.drawRoundRect(r, 18f, 18f, stroke(ink, 3f, 220))
        c.drawText(s.label.uppercase(), l + 22f, t + 38f, pt(0xFF7A6246.toInt(), 22f, false, spacing = 0.12f, face = Typeface.SERIF))
        fitText(c, s.value, l + 22f, t + 90f, pt(ink, 52f, true, face = Typeface.SERIF), cw - 44f)
    }
    if (d.dest.isNotEmpty()) {
        val y = H - FOOT - 30f
        c.drawText("TUJUAN", 64f, y - 56f, pt(0xFF7A6246.toInt(), 22f, spacing = 0.14f, face = Typeface.SERIF))
        fitText(c, d.dest, 64f, y, pt(ink, 46f, true, face = Typeface.SERIF), W - 128f)
    }
    return ink
}
