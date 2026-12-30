package com.turing.rider.customtrip

import com.turing.rider.data.TrackCodec
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Perjalanan kustom/simulasi (untuk perjalanan yang lokasinya tidak sempat direkam). Murni Kotlin, tanpa Android,
 * supaya perhitungannya bisa diuji di JVM. Hasilnya dipetakan ke TripEntity oleh lapisan Android.
 */

data class LatLon(val lat: Double, val lon: Double)

/** Titik di rute: [0] awal, terakhir = tujuan, di antaranya = "lewat". */
data class Waypoint(val lat: Double, val lon: Double, val name: String) {
    val ll get() = LatLon(lat, lon)
}

/**
 * Data tambahan perjalanan kustom yang TIDAK muat di TripEntity. Disimpan terpisah (CustomTripStore) agar skema
 * database tidak berubah.
 */
data class TripExtras(
    /** Rata-rata kecepatan BERJALAN (km/j) sesuai input pengguna; 0 = hitung dari jarak/durasi. */
    val avgKmh: Int = 0,
    val stops: Int = 0,
    val stopMin: Int = 0,
    val stopPoints: List<Pair<Double, Double>> = emptyList(),
    val via: List<String> = emptyList(),
    /** true = rute mengikuti jalan (OSRM); false = garis lurus antar titik. */
    val roadRouted: Boolean = false
) {
    fun serialize(): String = listOf(
        "avg" to avgKmh.toString(), "stops" to stops.toString(), "stopMin" to stopMin.toString(),
        "sp" to TrackCodec.encode(stopPoints), "via" to via.joinToString("\u001F"), "road" to (if (roadRouted) "1" else "0")
    ).joinToString("\n") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }

    companion object {
        fun parse(s: String): TripExtras? = try {
            val m = parseKv(s)
            TripExtras(
                avgKmh = m["avg"]?.toIntOrNull() ?: 0, stops = m["stops"]?.toIntOrNull() ?: 0, stopMin = m["stopMin"]?.toIntOrNull() ?: 0,
                stopPoints = TrackCodec.decode(m["sp"].orEmpty()),
                via = m["via"].orEmpty().split("\u001F").filter { it.isNotEmpty() },
                roadRouted = m["road"] == "1"
            )
        } catch (_: Exception) { null }
    }
}

/** Isi TripEntity (dipetakan di lapisan Android agar file ini bebas Room). */
data class PlannedTrip(
    val id: Long, val endTime: Long, val distanceM: Float, val maxSpeedKmh: Int, val durationMs: Long,
    val track: String, val dest: String
)

data class CustomTrip(val trip: PlannedTrip, val extras: TripExtras) {
    /** Untuk dibawa lewat Intent ke TripPosterActivity (perjalanan yang tidak disimpan ke riwayat). */
    fun encode(): String = listOf(
        "id" to trip.id.toString(), "end" to trip.endTime.toString(), "dist" to trip.distanceM.toString(),
        "max" to trip.maxSpeedKmh.toString(), "dur" to trip.durationMs.toString(), "track" to trip.track, "dest" to trip.dest,
        "extras" to extras.serialize()
    ).joinToString("\n") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }

    companion object {
        fun decode(s: String): CustomTrip? = try {
            val m = parseKv(s)
            CustomTrip(
                PlannedTrip(
                    m["id"]!!.toLong(), m["end"]!!.toLong(), m["dist"]!!.toFloat(), m["max"]!!.toInt(), m["dur"]!!.toLong(),
                    m["track"].orEmpty(), m["dest"].orEmpty()
                ),
                TripExtras.parse(m["extras"].orEmpty()) ?: TripExtras()
            )
        } catch (_: Exception) { null }
    }
}

private fun parseKv(s: String): Map<String, String> {
    val m = HashMap<String, String>()
    for (line in s.split("\n")) {
        val i = line.indexOf('=')
        if (i > 0) m[line.substring(0, i)] = URLDecoder.decode(line.substring(i + 1), "UTF-8")
    }
    return m
}

enum class PlanError { NEED_START_AND_DEST, BAD_SPEED, BAD_MAX_SPEED, BAD_DISTANCE, BAD_STOPS, BAD_STOP_MIN }

class PlanInput(
    val points: List<Waypoint>,
    val avgKmh: Int,
    /** 0 = otomatis (±1,4 x rata-rata). */
    val maxKmh: Int,
    /** null = pakai panjang rute. */
    val distanceKmOverride: Double?,
    val stops: Int,
    val stopMin: Int,
    val startTimeMs: Long
)

sealed class PlanOutcome {
    data class Ok(val trip: CustomTrip, val routeDistanceM: Double) : PlanOutcome()
    data class Invalid(val error: PlanError) : PlanOutcome()
}

object CustomTripPlanner {
    const val MAX_TRACK_POINTS = 300
    const val MIN_AVG = 5
    const val MAX_AVG = 250
    const val MAX_STOPS = 20
    const val MAX_STOP_MIN = 240
    const val MIN_DISTANCE_KM = 0.1
    const val MAX_DISTANCE_KM = 5_000.0

    fun haversineM(a: LatLon, b: LatLon): Double {
        val r = 6_371_000.0
        val p1 = a.lat * PI / 180; val p2 = b.lat * PI / 180
        val dp = p2 - p1; val dl = (b.lon - a.lon) * PI / 180
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * atan2(sqrt(h), sqrt(1 - h))
    }

    fun lengthM(pts: List<LatLon>): Double {
        var t = 0.0
        for (i in 1 until pts.size) t += haversineM(pts[i - 1], pts[i])
        return t
    }

    /** Garis lurus a->b yang dipadatkan tiap ±[stepM] meter (agar bisa diinterpolasi dan diperkecil). Termasuk kedua ujung. */
    fun densify(a: LatLon, b: LatLon, stepM: Double = 500.0): List<LatLon> {
        val n = max(1, ceil(haversineM(a, b) / stepM).toInt())
        return List(n + 1) { i -> val f = i / n.toDouble(); LatLon(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f) }
    }

    /** Gabungkan ruas-ruas; titik sambung yang sama tidak diduplikasi. */
    fun join(legs: List<List<LatLon>>): List<LatLon> {
        val out = ArrayList<LatLon>()
        for (leg in legs) for (p in leg) {
            if (out.isNotEmpty()) {
                val q = out.last()
                if (Math.abs(q.lat - p.lat) < 1e-9 && Math.abs(q.lon - p.lon) < 1e-9) continue
            }
            out += p
        }
        return out
    }

    /** Titik pada rute di pecahan jarak [f] (0..1). */
    fun pointAtFraction(pts: List<LatLon>, f: Double): LatLon {
        if (pts.isEmpty()) return LatLon(0.0, 0.0)
        if (pts.size == 1) return pts[0]
        val total = lengthM(pts)
        if (total <= 0.0) return pts[0]
        var target = total * f.coerceIn(0.0, 1.0)
        for (i in 1 until pts.size) {
            val seg = haversineM(pts[i - 1], pts[i])
            if (target <= seg || i == pts.size - 1) {
                val t = if (seg <= 0.0) 0.0 else (target / seg).coerceIn(0.0, 1.0)
                return LatLon(pts[i - 1].lat + (pts[i].lat - pts[i - 1].lat) * t, pts[i - 1].lon + (pts[i].lon - pts[i - 1].lon) * t)
            }
            target -= seg
        }
        return pts.last()
    }

    /** [n] titik berhenti terbagi rata sepanjang rute (tidak di titik awal/akhir). */
    fun stopPoints(pts: List<LatLon>, n: Int): List<LatLon> =
        if (n <= 0 || pts.size < 2) emptyList() else List(n) { i -> pointAtFraction(pts, (i + 1) / (n + 1.0)) }

    /** Kurangi menjadi paling banyak [max] titik (rata menurut indeks), awal dan akhir selalu dipertahankan. */
    fun downsample(pts: List<LatLon>, max: Int = MAX_TRACK_POINTS): List<LatLon> {
        if (pts.size <= max || max < 2) return pts
        return List(max) { i -> pts[(i * (pts.size - 1).toDouble() / (max - 1)).roundToInt()] }
    }

    fun defaultMaxKmh(avg: Int): Int = max(avg + 10, ((avg * 1.4) / 5).roundToInt() * 5)

    fun validate(i: PlanInput): PlanError? = when {
        i.points.size < 2 -> PlanError.NEED_START_AND_DEST
        i.avgKmh !in MIN_AVG..MAX_AVG -> PlanError.BAD_SPEED
        i.maxKmh != 0 && (i.maxKmh < i.avgKmh || i.maxKmh > 400) -> PlanError.BAD_MAX_SPEED
        i.distanceKmOverride != null && i.distanceKmOverride !in MIN_DISTANCE_KM..MAX_DISTANCE_KM -> PlanError.BAD_DISTANCE
        i.stops !in 0..MAX_STOPS -> PlanError.BAD_STOPS
        i.stopMin !in 0..MAX_STOP_MIN -> PlanError.BAD_STOP_MIN
        else -> null
    }

    /**
     * Susun perjalanan dari rute [legs] (satu ruas per pasang titik berurutan; bisa hasil OSRM atau garis lurus).
     *  - jarak   = [PlanInput.distanceKmOverride] bila diisi, selain itu panjang rute
     *  - durasi  = jarak / rata-rata kecepatan berjalan + (jumlah berhenti x lama berhenti)
     *  - id/awal = waktu mulai; akhir = awal + durasi
     */
    fun plan(input: PlanInput, legs: List<List<LatLon>>, roadRouted: Boolean): PlanOutcome {
        validate(input)?.let { return PlanOutcome.Invalid(it) }
        val full = join(legs)
        val routeM = lengthM(full)
        val distM = input.distanceKmOverride?.times(1000.0) ?: routeM
        val ridingMs = (distM / (input.avgKmh / 3.6) * 1000.0).roundToLong()
        val durationMs = ridingMs + input.stops * input.stopMin * 60_000L
        val maxKmh = if (input.maxKmh == 0) defaultMaxKmh(input.avgKmh) else input.maxKmh
        val stops = stopPoints(full, input.stops).map { it.lat to it.lon }
        val track = TrackCodec.encode(downsample(full).map { it.lat to it.lon })
        val dest = input.points.last().name
        val via = input.points.subList(1, input.points.size - 1).map { it.name }
        val trip = PlannedTrip(input.startTimeMs, input.startTimeMs + durationMs, distM.toFloat(), maxKmh, durationMs, track, dest)
        return PlanOutcome.Ok(
            CustomTrip(trip, TripExtras(input.avgKmh, input.stops, input.stopMin, stops, via, roadRouted)), routeM
        )
    }
}
