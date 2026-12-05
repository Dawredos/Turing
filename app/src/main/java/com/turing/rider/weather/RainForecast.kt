package com.turing.rider.weather

import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.util.GeoPoint
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.roundToInt

/** Hasil analisis: hujan diperkirakan [minutes] menit lagi di titik sejauh [distanceM] meter di depan. */
data class RainAhead(val minutes: Int, val distanceM: Double, val mmPer15: Double) {
    val soon: Boolean get() = minutes < 3
    /** Dibulatkan ke kelipatan 5 menit (minimal 5) agar pesan tidak terkesan terlalu presisi. */
    val roundedMinutes: Int get() = ((minutes / 5.0).roundToInt() * 5).coerceAtLeast(5)
    /** 0 ringan, 1 sedang, 2 lebat. */
    val level: Int get() = when { mmPer15 >= 1.5 -> 2; mmPer15 >= 0.5 -> 1; else -> 0 }
}

/**
 * Prakiraan hujan dari Open-Meteo (gratis, tanpa API key): `minutely_15` precipitation (mm per 15 menit,
 * jumlah 15 menit SEBELUM stempel waktu). Satu permintaan memuat banyak titik sepanjang rute.
 * Fungsi memblokir: panggil dari Dispatchers.IO.
 */
object RainForecast {
    private const val BASE = "https://api.open-meteo.com/v1/forecast"
    /** Ambang hujan: 0,2 mm per 15 menit (~0,8 mm/jam = gerimis/hujan ringan). */
    const val THRESHOLD_MM = 0.2

    class Slot(val time: Long, val mm: Double)

    @Throws(IOException::class)
    fun fetch(points: List<GeoPoint>): List<List<Slot>> {
        require(points.isNotEmpty())
        val lat = points.joinToString(",") { String.format(Locale.US, "%.4f", it.latitude) }
        val lon = points.joinToString(",") { String.format(Locale.US, "%.4f", it.longitude) }
        val url = URL("$BASE?latitude=$lat&longitude=$lon&minutely_15=precipitation&forecast_minutely_15=16&timezone=GMT&timeformat=unixtime")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "MyTuring/1.0 (Android)")
        }
        try {
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IOException("HTTP $code")
            // Satu titik -> objek; banyak titik -> array objek
            val arr: JSONArray = if (body.trimStart().startsWith("[")) JSONArray(body) else JSONArray().put(JSONObject(body))
            return (0 until arr.length()).map { i -> parseSlots(arr.getJSONObject(i)) }
        } finally {
            conn.disconnect()
        }
    }

    private fun parseSlots(o: JSONObject): List<Slot> {
        val m = o.optJSONObject("minutely_15") ?: return emptyList()
        val t = m.optJSONArray("time") ?: return emptyList()
        val p = m.optJSONArray("precipitation") ?: return emptyList()
        val n = minOf(t.length(), p.length())
        return (0 until n).map { Slot(t.getLong(it), if (p.isNull(it)) 0.0 else p.getDouble(it)) }
    }

    /**
     * Cari titik pertama di rute yang diperkirakan hujan saat rider tiba.
     * [distances] = jarak (m) tiap titik dari posisi rider; [speedMs] = kecepatan rencana; [nowSec] = epoch detik.
     */
    fun firstRain(forecast: List<List<Slot>>, distances: List<Double>, speedMs: Double, nowSec: Long): RainAhead? {
        for (i in distances.indices) {
            val slots = forecast.getOrNull(i) ?: continue
            val etaSec = distances[i] / speedMs
            val arrival = nowSec + etaSec
            // Nilai pada stempel t = hujan 15 menit sebelum t: ambil slot pertama yang t >= waktu tiba
            val slot = slots.firstOrNull { it.time >= arrival } ?: continue
            if (slot.mm >= THRESHOLD_MM) return RainAhead((etaSec / 60.0).toInt(), distances[i], slot.mm)
        }
        return null
    }
}
