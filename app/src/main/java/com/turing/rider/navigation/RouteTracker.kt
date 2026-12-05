package com.turing.rider.navigation

import org.osmdroid.util.GeoPoint
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Menghitung posisi rider terhadap polyline rute: sisa jarak sepanjang jalur dan
 * jarak tegak lurus dari jalur (untuk mendeteksi keluar jalur).
 */
class RouteTracker(private val points: List<GeoPoint>) {

    data class Progress(val remainingMeters: Double, val offRouteMeters: Double)

    private class Hit(val index: Int, val distance: Double, val along: Double)

    private val cumulative = DoubleArray(points.size)
    val totalMeters: Double
    private var lastIndex = 0

    init {
        for (i in 1 until points.size) {
            cumulative[i] = cumulative[i - 1] + points[i - 1].distanceToAsDouble(points[i])
        }
        totalMeters = cumulative.last()
    }

    /** Titik di jalur pada jarak [along] meter dari awal rute (dijepit ke ujung-ujung rute). */
    fun pointAtAlong(along: Double): GeoPoint {
        if (along <= 0.0) return points.first()
        if (along >= totalMeters) return points.last()
        var lo = 0
        var hi = points.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (cumulative[mid] <= along) lo = mid else hi = mid
        }
        val seg = cumulative[hi] - cumulative[lo]
        val t = if (seg <= 1e-9) 0.0 else (along - cumulative[lo]) / seg
        return GeoPoint(
            points[lo].latitude + t * (points[hi].latitude - points[lo].latitude),
            points[lo].longitude + t * (points[hi].longitude - points[lo].longitude)
        )
    }

    fun progress(lat: Double, lon: Double): Progress {
        val mPerDegLat = 110_540.0
        val mPerDegLon = 111_320.0 * cos(Math.toRadians(lat))
        val last = points.size - 2

        // Cari dulu di sekitar posisi terakhir (cepat); jika jauh dari jalur, pindai seluruh rute.
        var best = scan(max(0, lastIndex - 3), min(last, lastIndex + 400), lat, lon, mPerDegLat, mPerDegLon)
        if (best.distance > 80.0) {
            val full = scan(0, last, lat, lon, mPerDegLat, mPerDegLon)
            if (full.distance < best.distance) best = full
        }
        lastIndex = best.index
        return Progress((totalMeters - best.along).coerceAtLeast(0.0), best.distance)
    }

    private fun scan(
        fromIndex: Int, toIndex: Int, lat: Double, lon: Double, mLat: Double, mLon: Double
    ): Hit {
        val to = toIndex.coerceAtLeast(0)
        val from = min(fromIndex, to)
        var bestD = Double.MAX_VALUE
        var bestI = from
        var bestAlong = 0.0
        for (i in from..to) {
            // Koordinat relatif terhadap posisi rider (rider = titik asal 0,0), dalam meter
            val ax = (points[i].longitude - lon) * mLon
            val ay = (points[i].latitude - lat) * mLat
            val bx = (points[i + 1].longitude - lon) * mLon
            val by = (points[i + 1].latitude - lat) * mLat
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 <= 1e-9) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
            val px = ax + t * dx
            val py = ay + t * dy
            val d = sqrt(px * px + py * py)
            if (d < bestD) {
                bestD = d
                bestI = i
                bestAlong = cumulative[i] + t * (cumulative[i + 1] - cumulative[i])
            }
        }
        return Hit(bestI, bestD, bestAlong)
    }
}
