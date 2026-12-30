package com.turing.rider.ui.poster

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.sin

/** Merender semua gaya baru ke PNG untuk diperiksa. Pakai: PosterPreviewKt <dirOut> [story] [photo] [dari] [sampai] */
fun sampleRoute(n: Int = 160): List<Pair<Double, Double>> = List(n) { i ->
    val t = i / (n - 1.0)
    (-6.9175 - 0.52 * t + 0.05 * sin(7 * t)) to (107.62 + 0.78 * t + 0.07 * sin(4 * t + 1.0))
}

fun samplePhoto(): Bitmap {
    val b = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888); val c = Canvas(b)
    c.drawRect(0f, 0f, 1600f, 1200f, Paint().apply { shader = LinearGradient(0f, 0f, 0f, 1200f, intArrayOf(0xFF6FB1E8.toInt(), 0xFFF3C98B.toInt(), 0xFF3F6B3A.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP) })
    c.drawCircle(1150f, 330f, 120f, Paint().apply { color = 0xFFFFF3B0.toInt() })
    val m = Paint().apply { color = 0xFF2F4F3A.toInt() }
    val p = android.graphics.Path(); p.moveTo(0f, 900f); p.lineTo(300f, 520f); p.lineTo(620f, 840f); p.lineTo(980f, 420f); p.lineTo(1600f, 900f); p.lineTo(1600f, 1200f); p.lineTo(0f, 1200f); p.close()
    c.drawPath(p, m)
    return b
}

internal fun sampleData(stopsOn: Boolean = true, long: Boolean = false): PosterData {
    val r = sampleRoute()
    val stops = if (stopsOn) listOf(r[40], r[85], r[125]) else emptyList()
    val stats = mutableListOf(
        PStat(StatKey.DIST, "Jarak", "182,4 km"), PStat(StatKey.DUR, "Durasi", "4j 36m"),
        PStat(StatKey.MAX, "Kecepatan maks", "96 km/j"), PStat(StatKey.AVG, "Rata-rata", "48 km/j")
    )
    if (stopsOn) stats += PStat(StatKey.STOPS, "Titik berhenti", "3x")
    return PosterData(
        title = if (long) "Touring Akhir Tahun Priangan Timur Bersama Komunitas" else "Touring Priangan",
        date = "12 Desember 2026", rider = "Budi", stats = stats,
        dest = if (long) "Pantai Pangandaran, Kabupaten Pangandaran, Jawa Barat, Indonesia" else "Pangandaran, Jawa Barat",
        route = r, stops = stops, via = listOf("Garut", "Tasikmalaya"), maxKmh = 96, avgKmh = 48
    )
}

fun main(args: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val out = File(args.getOrElse(0) { "/tmp/posters" }).apply { mkdirs() }
    val story = args.contains("story"); val photo = if (args.contains("photo")) samplePhoto() else null
    val long = args.contains("long"); val noStops = args.contains("nostops"); val noRoute = args.contains("noroute")
    val nums = args.filter { it.toIntOrNull() != null }.map { it.toInt() }
    val from = nums.getOrElse(0) { PosterStyles.FIRST }; val to = nums.getOrElse(1) { PosterStyles.LAST }
    val w = 1080; val h = if (story) 1920 else 1350
    for (st in from..to) {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(bmp)
        var d = sampleData(!noStops, long)
        if (noRoute) d = PosterData(d.title, d.date, d.rider, d.stats, d.dest, emptyList())
        if (args.contains("nostat")) d = PosterData(d.title, null, "", emptyList(), "", d.route, maxKmh = d.maxKmh, avgKmh = d.avgKmh)
        if (args.contains("empty")) d = PosterData("", null, "", emptyList(), "", emptyList())
        val wm = PosterStyles.draw(st, c, w, h, d, photo)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = wm; alpha = 235; textSize = 30f; typeface = android.graphics.Typeface.DEFAULT_BOLD; textAlign = Paint.Align.RIGHT }
        c.drawText("Created by MyTuring", w - 48f, h - 48f, p)
        ImageIO.write(bmp.img, "png", File(out, "style_%02d.png".format(st)))
        println("style $st ok")
    }
}
