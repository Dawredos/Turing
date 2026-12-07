package com.turing.rider.weather

import android.content.Context
import android.location.Location
import com.turing.rider.R
import com.turing.rider.navigation.NavState
import com.turing.rider.navigation.RouteTracker
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Satu titik prakiraan di rute: [km] dari posisi rider, perkiraan tiba [etaMs]. */
data class RouteRow(val km: Int, val etaMs: Long, val hour: WHour, val isDest: Boolean, val point: org.osmdroid.util.GeoPoint)

data class RouteReport(val rows: List<RouteRow>, val summary: String, val safe: Boolean, val destLine: String?, val destName: String? = null)

/** Prakiraan sepanjang rute aktif: ringkasan sebelum berangkat + cuaca di tujuan dan titik-titik rute. */
object RouteWeather {
    private val clock = SimpleDateFormat("HH:mm", Locale.getDefault())

    fun time(ms: Long): String = clock.format(Date(ms))

    /** Titik sampel: sekitar tiap 10 km (1-7 titik antara) + tujuan. */
    fun distances(remainingM: Double): List<Double> {
        if (remainingM < 3_000) return listOf(remainingM)
        val mid = min(7, max(1, ceil(remainingM / 10_000.0).toInt() - 1))
        return (1..mid).map { remainingM * it / (mid + 1) } + remainingM
    }

    /** Memblokir (jaringan): panggil dari Dispatchers.IO. Null bila rute/lokasi tidak cukup. */
    fun build(ctx: Context, nav: NavState, from: Location): RouteReport? {
        if (nav.route.size < 2 || nav.remainingMeters <= 0.0 || nav.remainingSeconds <= 0.0) return null
        val tracker = RouteTracker(nav.route)
        val remaining = tracker.progress(from.latitude, from.longitude).remainingMeters
        if (remaining <= 0.0) return null
        val along0 = tracker.totalMeters - remaining
        val secPerM = nav.remainingSeconds / nav.remainingMeters
        val ds = distances(remaining)
        val pts = ds.map { tracker.pointAtAlong(along0 + it) }
        val forecast = WeatherApi.fetch(pts, 48)
        val now = System.currentTimeMillis()
        val rows = ArrayList<RouteRow>()
        for (i in ds.indices) {
            val etaMs = now + (ds[i] * secPerM * 1000).toLong()
            val h = forecast.getOrNull(i)?.hourAt(etaMs / 1000) ?: continue
            rows.add(RouteRow(max(1, (ds[i] / 1000.0).roundToInt()), etaMs, h, i == ds.lastIndex, pts[i]))
        }
        if (rows.isEmpty()) return null
        return RouteReport(rows, summary(ctx, rows), isSafe(rows), destLine(ctx, rows.last(), nav.destinationName), nav.destinationName.ifBlank { null })
    }

    private fun rainy(h: WHour) = h.pop >= 50 || WeatherText.isRain(h.code)

    private fun isSafe(rows: List<RouteRow>) = rows.none { it.hour.pop >= 60 || WeatherText.isThunder(it.hour.code) }

    /** Contoh: "Rute aman, hujan 40% di km 25". */
    fun summary(ctx: Context, rows: List<RouteRow>, nameOf: (RouteRow) -> String? = { null }): String {
        fun at(r: RouteRow) = nameOf(r)?.let { " ($it)" }.orEmpty()
        rows.firstOrNull { WeatherText.isThunder(it.hour.code) }?.let {
            return ctx.getString(R.string.wx_sum_thunder, it.km, time(it.etaMs)) + at(it)
        }
        val worst = rows.maxByOrNull { it.hour.pop } ?: return ""
        val p = worst.hour.pop
        return when {
            p < 30 -> ctx.getString(R.string.wx_sum_safe)
            p < 60 -> ctx.getString(R.string.wx_sum_ok, p, worst.km) + at(worst)
            else -> ctx.getString(R.string.wx_sum_warn, p, worst.km, time(worst.etaMs)) + at(worst)
        }
    }

    /** Contoh: "Tanggamus: hujan 16:00 · 27°". */
    private fun destLine(ctx: Context, d: RouteRow, name: String): String {
        val cond = if (rainy(d.hour)) {
            if (WeatherText.isRain(d.hour.code)) WeatherText.describe(ctx, d.hour.code) else ctx.getString(R.string.wx_rain)
        } else WeatherText.describe(ctx, d.hour.code)
        val place = name.ifBlank { ctx.getString(R.string.wx_destination) }
        return ctx.getString(R.string.wx_dest_fmt, place, cond.lowercase(Locale.getDefault()), time(d.etaMs), d.hour.temp.roundToInt())
    }
}
