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

// ============================================================================ 14. Superbike Carbon
internal fun carbon(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    val red = 0xFFE5173F.toInt()
    c.drawRect(0f, 0f, W, H, fill(0xFF121315.toInt()))
    if (photo != null) { cover(c, w, h, photo); c.drawRect(0f, 0f, W, H, fill(0xFF0A0B0C.toInt(), 205)) }
    // anyaman karbon: kotak 14 px dengan dua nada
    var yy = 0f; var row = 0
    while (yy < H) {
        var xx = 0f; var col = 0
        while (xx < W) {
            val dark = (row + col) % 2 == 0
            c.drawRect(xx, yy, xx + 14f, yy + 14f, fill(if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(), if (dark) 40 else 9))
            xx += 14f; col++
        }
        yy += 14f; row++
    }
    // pita aksen merah diagonal
    c.drawPath(Path().apply { moveTo(0f, 0f); lineTo(190f, 0f); lineTo(0f, 330f); close() }, fill(red))
    c.drawPath(Path().apply { moveTo(214f, 0f); lineTo(250f, 0f); lineTo(0f, 436f); lineTo(0f, 372f); close() }, fill(red, 150))

    fitText(c, d.title.uppercase(), 112f, 150f, pt(Color.WHITE, 78f, true, italic = true, spacing = 0.02f), W - 170f)
    c.drawRect(112f, 172f, 112f + 210f, 182f, fill(red))
    if (d.sub.isNotEmpty()) c.drawText(ellip(d.sub, pt(Color.WHITE, 28f), W - 170f), 112f, 228f, pt(0xFFA7ADB4.toInt(), 28f, italic = true))

    val dist = d.v(StatKey.DIST) ?: ""
    val rest = d.stats.filter { it.key != StatKey.DIST }
    val destH = if (d.dest.isNotEmpty()) 120f else 0f
    val rows = (rest.size + 1) / 2
    val gridTop = H - FOOT - destH - rows * 112f - 10f
    // angka jarak raksasa bergradien logam
    val bigTop = gridTop - 30f
    if (dist.isNotEmpty()) {
        val metal = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 190f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC)
            shader = LinearGradient(0f, bigTop - 150f, 0f, bigTop + 20f, intArrayOf(0xFFFFFFFF.toInt(), 0xFFBFC5CC.toInt(), 0xFF7B828A.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            color = Color.WHITE
        }
        val label = (d.stat(StatKey.DIST)?.label ?: "").uppercase()
        c.drawText(label, 70f, bigTop - 168f, pt(red, 26f, true, spacing = 0.2f))
        while (metal.measureText(dist) > W - 140f && metal.textSize > 90f) metal.textSize -= 6f
        c.drawText(dist, 66f, bigTop, metal)
    }
    if (hasRoute(d)) {
        val box = RectF(90f, 290f, W - 90f, bigTop - 200f)
        if (box.height() > 150f) {
            val rm = RouteMap(d.route, box)
            drawRoute(c, rm, red, 12f, core = Color.WHITE)
            endMarks(c, rm, 15f, 0xFF22C55E.toInt(), Color.WHITE, 0xFF121315.toInt())
            stopMarks(c, rm, d.stops, 17f, Color.WHITE, 0xFF121315.toInt(), red)
        }
    }
    val cw = (W - 128f - 24f) / 2f
    rest.forEachIndexed { n, s ->
        val l = 64f + (n % 2) * (cw + 24f); val t = gridTop + (n / 2) * 112f
        c.drawRect(l, t, l + 8f, t + 92f, fill(red))
        c.drawText(s.label.uppercase(), l + 26f, t + 32f, pt(0xFFA7ADB4.toInt(), 21f, false, spacing = 0.14f))
        fitText(c, s.value, l + 26f, t + 84f, pt(Color.WHITE, 56f, true, italic = true), cw - 40f)
    }
    if (d.dest.isNotEmpty()) {
        val y = H - FOOT - 26f
        c.drawText("TUJUAN", 64f, y - 58f, pt(red, 21f, true, spacing = 0.16f))
        fitText(c, d.dest, 64f, y, pt(Color.WHITE, 44f, true, italic = true), W - 128f)
    }
    return Color.WHITE
}

// ============================================================================ 15. Adventure / Touring
internal fun adventure(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    val sand = 0xFFE9DFC3.toInt(); val orange = 0xFFFF8A3D.toInt(); val dark = 0xFF1B281E.toInt()
    c.drawRect(0f, 0f, W, H, fill(dark))
    if (photo != null) { cover(c, w, h, photo); c.drawRect(0f, 0f, W, H, fill(dark, 200)) }
    // kontur samar
    for (k in 1..16) {
        val path = Path(); val r0 = 90f + k * 52f
        for (s in 0..100) {
            val th = s / 100.0 * 2 * PI
            val rr = r0 * (1f + 0.15f * wave(th * 1.4, 1.3 + k * 0.1).toFloat())
            val x = W * 0.78f + (rr * cos(th)).toFloat(); val y = H * 0.30f + (rr * 0.85f * sin(th)).toFloat()
            if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close(); c.drawPath(path, stroke(sand, 2f, 26, false))
    }
    c.drawText("EXPEDITION LOG", 72f, 112f, pt(orange, 26f, true, spacing = 0.28f))
    val tl = wrapLines(d.title.uppercase(), pt(sand, 84f, true), W - 460f, 2)
    tl.forEachIndexed { i, line -> c.drawText(line, 70f, 200f + i * 92f, pt(sand, 84f, true)) }
    val subY = 200f + tl.size * 92f - 20f
    if (d.sub.isNotEmpty()) c.drawText(ellip(d.sub, pt(sand, 28f), W - 460f), 72f, subY + 40f, pt(sand, 28f, alpha = 200))
    // lencana jarak
    val bx = W - 180f; val by = 210f
    val dist = d.v(StatKey.DIST) ?: ""
    if (dist.isNotEmpty()) {
        c.drawCircle(bx, by, 132f, fill(orange)); c.drawCircle(bx, by, 132f, stroke(sand, 6f))
        c.drawCircle(bx, by, 112f, stroke(dark, 3f).apply { pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f) })
        val parts = dist.split(" ")
        fitText(c, parts.firstOrNull() ?: dist, bx, by + 12f, pt(dark, 66f, true, Paint.Align.CENTER), 190f)
        c.drawText((parts.getOrNull(1) ?: "").uppercase(), bx, by + 56f, pt(dark, 28f, true, Paint.Align.CENTER, 0.1f))
        c.drawText("TEMPUH", bx, by - 52f, pt(dark, 20f, true, Paint.Align.CENTER, 0.2f))
    }

    val rest = d.stats.filter { it.key != StatKey.DIST }
    val barH = 96f
    val destH = if (d.dest.isNotEmpty()) 130f else 0f
    val listTop = H - FOOT - destH - rest.size * (barH + 10f)
    if (hasRoute(d)) {
        val box = RectF(100f, max(380f, subY + 80f), W - 100f, listTop - 34f)
        if (box.height() > 170f) {
            val rm = RouteMap(d.route, box)
            val path = rm.path()
            c.drawPath(path, stroke(sand, 20f, 230)); c.drawPath(path, stroke(orange, 10f))
            endMarks(c, rm, 15f, 0xFF65A30D.toInt(), 0xFFDC2626.toInt(), sand)
            stopMarks(c, rm, d.stops, 16f, sand, dark, orange)
        }
    }
    rest.forEachIndexed { i, s ->
        val t = listTop + i * (barH + 10f)
        c.drawRoundRect(RectF(64f, t, W - 64f, t + barH), 16f, 16f, fill(sand, 28))
        c.drawRect(64f, t + 14f, 74f, t + barH - 14f, fill(orange))
        c.drawText(s.label.uppercase(), 100f, t + 56f, pt(sand, 25f, false, spacing = 0.14f, alpha = 210))
        fitText(c, s.value, W - 92f, t + 66f, pt(sand, 54f, true, Paint.Align.RIGHT), W * 0.5f)
    }
    if (d.dest.isNotEmpty()) {
        val y = H - FOOT - 62f
        val rb = Path().apply { moveTo(48f, y - 52f); lineTo(W - 48f, y - 52f); lineTo(W - 78f, y); lineTo(W - 48f, y + 52f); lineTo(48f, y + 52f); lineTo(78f, y); close() }
        c.drawPath(rb, fill(orange))
        fitText(c, d.dest.uppercase(), W / 2, y + 16f, pt(dark, 40f, true, Paint.Align.CENTER, 0.04f), W - 250f)
    }
    return sand
}

// ============================================================================ 16. Editorial
internal fun editorial(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    val ink = 0xFF111111.toInt(); val gray = 0xFF6B6B6B.toInt(); val paper = 0xFFFAF9F5.toInt()
    c.drawRect(0f, 0f, W, H, fill(paper))
    c.drawRect(60f, 70f, W - 60f, 76f, fill(ink))
    c.drawText("MYTURING  \u2022  CATATAN PERJALANAN", 60f, 120f, pt(ink, 22f, true, spacing = 0.22f))
    if (d.date != null) c.drawText(d.date.uppercase(), W - 60f, 120f, pt(gray, 22f, false, Paint.Align.RIGHT, 0.12f))
    c.drawLine(60f, 140f, W - 60f, 140f, stroke(ink, 1.5f, 255, false))
    val tp = pt(ink, 132f, true, face = Typeface.SERIF)
    var lines = wrapLines(d.title, tp, W - 120f, 2).ifEmpty { listOf("") }
    while (lines.any { tp.measureText(it) > W - 120f } && tp.textSize > 64f) { tp.textSize -= 6f; lines = wrapLines(d.title, tp, W - 120f, 2) }
    val lead = tp.textSize * 1.02f
    lines.forEachIndexed { i, ln -> c.drawText(ln, 60f, 140f + tp.textSize * 0.95f + i * lead, tp) }
    var y = 140f + tp.textSize * 0.95f + (lines.size - 1) * lead + 54f
    if (d.rider.isNotEmpty()) { c.drawText("Ditulis oleh ${d.rider}", 60f, y, pt(gray, 30f, false, face = Typeface.SERIF, italic = true)); y += 30f }
    y += 18f

    val bottom = H - FOOT - 20f
    val destH = if (d.dest.isNotEmpty()) 150f else 0f
    val hasPhoto = photo != null
    val contentBottom = bottom - destH
    var colTop = y
    if (hasPhoto) {
        val ph = RectF(60f, y, W - 60f, y + (contentBottom - y) * 0.36f)
        coverBox(c, ph, photo!!)
        if (hasRoute(d)) {
            val box = RectF(ph.right - 250f, ph.top + 26f, ph.right - 40f, ph.top + 180f)
            c.drawRoundRect(RectF(ph.right - 272f, ph.top + 12f, ph.right - 16f, ph.top + 196f), 20f, 20f, fill(Color.WHITE, 225))
            val rm = RouteMap(d.route, box)
            c.drawPath(rm.path(), stroke(ink, 5f))
            endMarks(c, rm, 8f, 0xFF16A34A.toInt(), 0xFFDC2626.toInt(), Color.WHITE)
        }
        colTop = ph.bottom + 34f
    }
    val stats = d.stats
    if (hasPhoto) {
        // dua kolom agar semua statistik muat
        val cw = (W - 120f - 40f) / 2f
        val rowH = min(112f, (contentBottom - colTop) / max(1, (stats.size + 1) / 2))
        stats.forEachIndexed { i, s ->
            val l = 60f + (i % 2) * (cw + 40f); val t = colTop + (i / 2) * rowH
            c.drawLine(l, t, l + cw, t, stroke(ink, 1.2f, 255, false))
            c.drawText(s.label.uppercase(), l, t + 32f, pt(gray, 19f, false, spacing = 0.16f))
            fitText(c, s.value, l + cw, t + rowH - 22f, pt(ink, min(56f, rowH * 0.5f), true, Paint.Align.RIGHT, face = Typeface.SERIF), cw - 8f)
        }
    } else {
        val leftW = if (hasRoute(d)) (W - 120f) * 0.52f else W - 120f
        val rowH = min(104f, (contentBottom - colTop) / max(1, stats.size))
        stats.forEachIndexed { i, s ->
            val t = colTop + i * rowH
            c.drawLine(60f, t, 60f + leftW, t, stroke(ink, 1.2f, 255, false))
            c.drawText(s.label.uppercase(), 60f, t + 34f, pt(gray, 20f, false, spacing = 0.16f))
            fitText(c, s.value, 60f + leftW, t + rowH - 20f, pt(ink, min(64f, rowH * 0.62f), true, Paint.Align.RIGHT, face = Typeface.SERIF), leftW - 10f)
        }
        if (hasRoute(d)) {
            val box = RectF(60f + leftW + 50f, colTop, W - 60f, contentBottom - 10f)
            if (box.height() > 120f) {
                val rm = RouteMap(d.route, box)
                c.drawPath(rm.path(), stroke(ink, 5f))
                endMarks(c, rm, 10f, 0xFF16A34A.toInt(), 0xFFDC2626.toInt(), paper)
                stopMarks(c, rm, d.stops, 13f, ink, Color.WHITE, paper)
            }
        }
    }
    if (d.dest.isNotEmpty()) {
        val ty = bottom - destH + 22f
        c.drawLine(60f, ty, W - 60f, ty, stroke(ink, 4f, 255, false))
        c.drawText("\u201C", 60f, ty + 110f, pt(0xFFE5342B.toInt(), 130f, true, face = Typeface.SERIF))
        c.drawText("TUJUAN", 150f, ty + 52f, pt(gray, 20f, false, spacing = 0.18f))
        fitText(c, d.dest, 150f, ty + 104f, pt(ink, 46f, false, face = Typeface.SERIF, italic = true), W - 210f)
    }
    return ink
}

// ============================================================================ 17. Pastel
internal fun pastel(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    val plum = 0xFF3D2C5A.toInt()
    c.drawRect(0f, 0f, W, H, Paint().apply { shader = LinearGradient(0f, 0f, W, H, 0xFFFFE3D8.toInt(), 0xFFDDEBFF.toInt(), Shader.TileMode.CLAMP) })
    if (photo != null) { cover(c, w, h, photo); c.drawRect(0f, 0f, W, H, fill(0xFFFFF4EE.toInt(), 205)) }
    c.drawCircle(W - 80f, 90f, 170f, fill(0xFFFFFFFF.toInt(), 90)); c.drawCircle(60f, H - 200f, 190f, fill(0xFFFFFFFF.toInt(), 80))
    fitText(c, d.title, 64f, 150f, pt(plum, 76f, true), W - 128f)
    if (d.sub.isNotEmpty()) c.drawText(ellip(d.sub, pt(plum, 30f), W - 128f), 64f, 206f, pt(plum, 30f, alpha = 190))

    val colors = intArrayOf(0xFFFFC9D9.toInt(), 0xFFC9F0DC.toInt(), 0xFFFFEDB5.toInt(), 0xFFD7D0FF.toInt(), 0xFFC4E4FF.toInt())
    val rows = (d.stats.size + 1) / 2
    val destH = if (d.dest.isNotEmpty()) 120f else 0f
    val cellH = 138f
    val gridTop = H - FOOT - destH - rows * (cellH + 16f)
    // kartu rute besar
    val card = RectF(48f, 256f, W - 48f, gridTop - 24f)
    if (card.height() > 200f) {
        c.drawRoundRect(card, 52f, 52f, fill(Color.WHITE, 235))
        if (hasRoute(d)) {
            val rm = RouteMap(d.route, RectF(card.left + 70f, card.top + 60f, card.right - 70f, card.bottom - 60f))
            val path = rm.path()
            c.drawPath(path, stroke(0xFFB9A8FF.toInt(), 26f, 90)); c.drawPath(path, stroke(0xFF7C6CF2.toInt(), 12f))
            endMarks(c, rm, 15f, 0xFF34D399.toInt(), 0xFFFF7AA2.toInt(), Color.WHITE)
            stopMarks(c, rm, d.stops, 17f, 0xFFFFC857.toInt(), plum, Color.WHITE)
        }
    }
    val cw = (W - 96f - 16f) / 2f
    d.stats.forEachIndexed { n, s ->
        val l = 48f + (n % 2) * (cw + 16f); val t = gridTop + (n / 2) * (cellH + 16f)
        c.drawRoundRect(RectF(l, t, l + cw, t + cellH), 40f, 40f, fill(colors[n % colors.size]))
        c.drawText(s.label, l + 30f, t + 44f, pt(plum, 24f, true, alpha = 200))
        fitText(c, s.value, l + 30f, t + 108f, pt(plum, 58f, true), cw - 60f)
    }
    if (d.dest.isNotEmpty()) {
        val pill = RectF(48f, H - FOOT - 92f, W - 48f, H - FOOT - 8f)
        c.drawRoundRect(pill, 42f, 42f, fill(plum))
        fitText(c, "Tujuan: " + d.dest, W / 2, pill.centerY() + 15f, pt(Color.WHITE, 40f, true, Paint.Align.CENTER), W - 150f)
    }
    return plum
}

// ============================================================================ 18. Arcade (pixel)
internal fun arcade(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    val mono = Typeface.MONOSPACE
    val yellow = 0xFFFFE600.toInt(); val cyan = 0xFF00E5FF.toInt(); val pink = 0xFFFF3EA5.toInt(); val green = 0xFF39FF14.toInt()
    c.drawRect(0f, 0f, W, H, fill(0xFF05050F.toInt()))
    if (photo != null) { cover(c, w, h, photo); c.drawRect(0f, 0f, W, H, fill(0xFF05050F.toInt(), 215)) }
    // bintang piksel
    for (i in 0 until 70) {
        val x = ((i * 7919) % 1080).toFloat(); val y = ((i * 104729) % h).toFloat()
        c.drawRect(x, y, x + 6f, y + 6f, fill(if (i % 3 == 0) cyan else Color.WHITE, 120))
    }
    fun pixFrame(r: RectF, col: Int) {
        val s = 12f
        c.drawRect(r.left + s, r.top, r.right - s, r.top + s, fill(col)); c.drawRect(r.left + s, r.bottom - s, r.right - s, r.bottom, fill(col))
        c.drawRect(r.left, r.top + s, r.left + s, r.bottom - s, fill(col)); c.drawRect(r.right - s, r.top + s, r.right, r.bottom - s, fill(col))
    }
    c.drawText("1UP", 64f, 100f, pt(pink, 34f, true, face = mono, spacing = 0.1f))
    c.drawText("HI-SCORE", W / 2, 100f, pt(pink, 34f, true, Paint.Align.CENTER, 0.1f, face = mono))
    fitText(c, d.title.uppercase(), W / 2, 200f, pt(yellow, 84f, true, Paint.Align.CENTER, face = mono), W - 120f)
    if (d.sub.isNotEmpty()) c.drawText(ellip(d.sub.uppercase(), pt(cyan, 26f, face = mono), W - 120f), W / 2, 252f, pt(cyan, 26f, true, Paint.Align.CENTER, 0.06f, face = mono))

    val rest = d.stats.filter { it.key != StatKey.DIST }
    val dist = d.v(StatKey.DIST)
    val destH = if (d.dest.isNotEmpty()) 130f else 20f
    val gridRows = (rest.size + 1) / 2
    val gridTop = H - FOOT - destH - gridRows * 118f
    val scoreTop = gridTop - 190f
    // peta piksel (rute dikuantisasi ke kisi 22 px)
    val mapBox = RectF(64f, 300f, W - 64f, scoreTop - 20f)
    if (mapBox.height() > 160f) {
        pixFrame(mapBox, 0xFF3B3B8F.toInt())
        if (hasRoute(d)) {
            val rm = RouteMap(d.route, RectF(mapBox.left + 40f, mapBox.top + 36f, mapBox.right - 40f, mapBox.bottom - 36f))
            val cell = 22f
            val seen = HashSet<Long>()
            for (p in d.route) {
                val gx = (rm.x(p) / cell).toInt(); val gy = (rm.y(p) / cell).toInt()
                if (seen.add(gx * 100000L + gy)) c.drawRect(gx * cell, gy * cell, gx * cell + cell - 3f, gy * cell + cell - 3f, fill(green))
            }
            for (sp in d.stops) {
                val gx = (rm.x(sp) / cell).toInt(); val gy = (rm.y(sp) / cell).toInt()
                c.drawRect(gx * cell - 6f, gy * cell - 6f, gx * cell + cell + 3f, gy * cell + cell + 3f, fill(yellow))
                c.drawRect(gx * cell, gy * cell, gx * cell + cell - 3f, gy * cell + cell - 3f, fill(0xFFB38600.toInt()))
            }
            val a = d.route.first(); val b = d.route.last()
            c.drawRect((rm.x(a) / cell).toInt() * cell - 8f, (rm.y(a) / cell).toInt() * cell - 8f, (rm.x(a) / cell).toInt() * cell + cell + 5f, (rm.y(a) / cell).toInt() * cell + cell + 5f, fill(cyan))
            c.drawRect((rm.x(b) / cell).toInt() * cell - 8f, (rm.y(b) / cell).toInt() * cell - 8f, (rm.x(b) / cell).toInt() * cell + cell + 5f, (rm.y(b) / cell).toInt() * cell + cell + 5f, fill(pink))
        }
    }
    if (dist != null) {
        c.drawText("SCORE", 64f, scoreTop + 40f, pt(cyan, 30f, true, spacing = 0.2f, face = mono))
        fitText(c, dist.uppercase(), 64f, scoreTop + 150f, pt(Color.WHITE, 118f, true, face = mono), W - 128f)
    }
    val cw = (W - 128f - 20f) / 2f
    val cols = intArrayOf(yellow, cyan, pink, green, yellow)
    rest.forEachIndexed { n, s ->
        val l = 64f + (n % 2) * (cw + 20f); val t = gridTop + (n / 2) * 118f
        pixFrame(RectF(l, t, l + cw, t + 100f), cols[n % cols.size])
        c.drawText(s.label.uppercase().take(16), l + 28f, t + 38f, pt(cols[n % cols.size], 20f, true, spacing = 0.1f, face = mono))
        fitText(c, s.value.uppercase(), l + 28f, t + 84f, pt(Color.WHITE, 44f, true, face = mono), cw - 56f)
    }
    if (d.dest.isNotEmpty()) {
        c.drawText("STAGE", 64f, H - FOOT - 70f, pt(pink, 22f, true, spacing = 0.2f, face = mono))
        fitText(c, d.dest.uppercase(), 64f, H - FOOT - 22f, pt(yellow, 42f, true, face = mono), W - 128f)
    }
    return Color.WHITE
}

// ============================================================================ 19. Pegunungan
internal fun mountain(c: Canvas, w: Int, h: Int, d: PosterData, photo: Bitmap?): Int {
    val W = w.toFloat(); val H = h.toFloat()
    val horizon = H * 0.44f
    c.drawRect(0f, 0f, W, H, Paint().apply { shader = LinearGradient(0f, 0f, 0f, horizon + 80f, intArrayOf(0xFF1B1F4B.toInt(), 0xFF6B3FA0.toInt(), 0xFFFF7F6B.toInt(), 0xFFFFC98B.toInt()), floatArrayOf(0f, 0.4f, 0.8f, 1f), Shader.TileMode.CLAMP) })
    if (photo != null) { c.save(); c.clipRect(0f, 0f, W, horizon + 80f); cover(c, w, h, photo); c.drawRect(0f, 0f, W, horizon + 80f, fill(0xFF1B1F4B.toInt(), 150)); c.restore() }
    for (i in 0 until 60) {
        val x = ((i * 7919) % 1080).toFloat(); val y = ((i * 104729) % (horizon * 0.7f).toInt()).toFloat()
        c.drawCircle(x, y, 2.5f, fill(Color.WHITE, 150))
    }
    c.drawCircle(W * 0.78f, horizon - 210f, 78f, fill(0xFFFFF1C9.toInt(), 235))
    // tiga lapis gunung
    fun layer(base: Float, amp: Float, seed: Double, color: Int, freq: Double) {
        val p = Path(); p.moveTo(0f, H)
        var x = 0f
        while (x <= W + 20f) {
            val ridge = abs3(wave(x / W * freq * 2 * PI, seed))
            p.lineTo(x, base - (ridge * amp).toFloat()); x += 18f
        }
        p.lineTo(W, H); p.close(); c.drawPath(p, fill(color))
    }
    layer(horizon + 40f, 190f, 0.4, 0xFF8E5BA8.toInt(), 1.4)
    layer(horizon + 120f, 170f, 2.2, 0xFF4B2E83.toInt(), 1.9)
    layer(horizon + 210f, 150f, 4.6, 0xFF241A4F.toInt(), 2.4)
    // blok bawah gelap untuk statistik
    val bottomTop = horizon + 250f
    c.drawRect(0f, bottomTop, W, H, fill(0xFF150F33.toInt()))

    val tp = pt(Color.WHITE, 84f, true, Paint.Align.CENTER, 0.02f).apply { setShadowLayer(10f, 0f, 3f, 0x66000000) }
    fitText(c, d.title, W / 2, 160f, tp, W - 120f)
    if (d.sub.isNotEmpty()) c.drawText(ellip(d.sub, pt(Color.WHITE, 30f), W - 120f), W / 2, 214f, pt(0xFFFFE9D6.toInt(), 30f, align = Paint.Align.CENTER))
    if (hasRoute(d)) {
        val rm = RouteMap(d.route, RectF(130f, 270f, W - 130f, horizon + 70f))
        val path = rm.path()
        c.drawPath(path, stroke(Color.WHITE, 24f, 40)); c.drawPath(path, stroke(Color.WHITE, 8f).apply { pathEffect = DashPathEffect(floatArrayOf(22f, 16f), 0f) })
        endMarks(c, rm, 14f, 0xFF34D399.toInt(), 0xFFFF7A59.toInt())
        stopMarks(c, rm, d.stops, 16f, 0xFFFFD166.toInt(), 0xFF241A4F.toInt())
    }
    val rows = (d.stats.size + 1) / 2
    val destH = if (d.dest.isNotEmpty()) 110f else 0f
    val rowH = min(110f, (H - FOOT - destH - bottomTop - 30f) / max(1, rows))
    val cw = (W - 128f) / 2f
    d.stats.forEachIndexed { n, s ->
        val x = 64f + (n % 2) * cw; val y = bottomTop + 26f + (n / 2) * rowH
        c.drawText(s.label.uppercase(), x, y + 26f, pt(0xFFFFB38A.toInt(), 21f, false, spacing = 0.14f))
        fitText(c, s.value, x, y + 26f + rowH * 0.55f, pt(Color.WHITE, min(54f, rowH * 0.5f), true), cw - 30f)
    }
    if (d.dest.isNotEmpty()) {
        c.drawText("TUJUAN", 64f, H - FOOT - 66f, pt(0xFFFFB38A.toInt(), 21f, false, spacing = 0.14f))
        fitText(c, d.dest, 64f, H - FOOT - 18f, pt(Color.WHITE, 42f, true), W - 128f)
    }
    return Color.WHITE
}

private fun abs3(v: Double): Double = Math.abs(v) * 0.9 + 0.1
