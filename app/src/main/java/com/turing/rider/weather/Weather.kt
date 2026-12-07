package com.turing.rider.weather

import android.content.Context
import com.turing.rider.R
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.util.GeoPoint
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Satu jam prakiraan. [time] = epoch detik awal jam. */
data class WHour(
    val time: Long, val temp: Double, val feels: Double, val pop: Int,
    val code: Int, val uv: Double, val wind: Double, val day: Boolean
)

/** Kondisi saat ini. */
data class WCurrent(val temp: Double, val feels: Double, val code: Int, val wind: Double, val day: Boolean)

data class WPoint(val current: WCurrent?, val hours: List<WHour>) {
    /** Jam yang mencakup [epochSec]; null bila di luar rentang prakiraan. */
    fun hourAt(epochSec: Long): WHour? {
        val first = hours.firstOrNull() ?: return null
        if (epochSec < first.time) return first
        val h = hours.lastOrNull { it.time <= epochSec } ?: return null
        return if (epochSec - h.time < 3600) h else null
    }
}

/** Klien Open-Meteo (gratis, tanpa API key). Memblokir: panggil dari Dispatchers.IO. */
object WeatherApi {
    private const val BASE = "https://api.open-meteo.com/v1/forecast"

    @Throws(IOException::class)
    fun fetch(points: List<GeoPoint>, hours: Int): List<WPoint> {
        require(points.isNotEmpty())
        val lat = points.joinToString(",") { String.format(Locale.US, "%.4f", it.latitude) }
        val lon = points.joinToString(",") { String.format(Locale.US, "%.4f", it.longitude) }
        val url = URL(
            "$BASE?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m,is_day" +
                "&hourly=temperature_2m,apparent_temperature,precipitation_probability,weather_code,uv_index,wind_speed_10m,is_day" +
                "&forecast_hours=$hours&wind_speed_unit=kmh&timezone=GMT&timeformat=unixtime"
        )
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
            val arr: JSONArray = if (body.trimStart().startsWith("[")) JSONArray(body) else JSONArray().put(JSONObject(body))
            return (0 until arr.length()).map { parse(arr.getJSONObject(it)) }
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(o: JSONObject): WPoint {
        val c = o.optJSONObject("current")?.let {
            WCurrent(
                it.optDouble("temperature_2m", 0.0), it.optDouble("apparent_temperature", 0.0),
                it.optInt("weather_code", 0), it.optDouble("wind_speed_10m", 0.0), it.optInt("is_day", 1) == 1
            )
        }
        val h = o.optJSONObject("hourly")
        val t = h?.optJSONArray("time") ?: return WPoint(c, emptyList())
        fun d(k: String, i: Int) = h.optJSONArray(k)?.optDouble(i, 0.0) ?: 0.0
        fun n(k: String, i: Int) = h.optJSONArray(k)?.optInt(i, 0) ?: 0
        val list = (0 until t.length()).map { i ->
            WHour(
                t.getLong(i), d("temperature_2m", i), d("apparent_temperature", i), n("precipitation_probability", i),
                n("weather_code", i), d("uv_index", i), d("wind_speed_10m", i), n("is_day", i) == 1
            )
        }
        return WPoint(c, list)
    }
}

/** Teks dan ikon (emoji) untuk kode cuaca WMO. */
object WeatherText {
    fun isRain(code: Int) = code in 51..67 || code in 80..82 || code >= 95
    fun isThunder(code: Int) = code >= 95

    /** Tingkat keparahan untuk memilih kondisi "terburuk" dalam sehari. */
    fun severity(code: Int): Int = when {
        code >= 95 -> 5
        code in 65..67 || code == 82 -> 4
        code in 61..64 || code in 80..81 -> 3
        code in 51..57 -> 2
        code == 45 || code == 48 -> 1
        else -> 0
    }

    fun describe(ctx: Context, code: Int): String = ctx.getString(
        when (code) {
            0 -> R.string.wx_clear
            1 -> R.string.wx_mostly_clear
            2 -> R.string.wx_partly_cloudy
            3 -> R.string.wx_overcast
            45, 48 -> R.string.wx_fog
            in 51..57 -> R.string.wx_drizzle
            in 61..64, 80, 81 -> R.string.wx_rain
            65, 66, 67, 82 -> R.string.wx_heavy_rain
            in 95..99 -> R.string.wx_thunder
            else -> R.string.wx_cloudy
        }
    )

    fun emoji(code: Int, day: Boolean): String = when (code) {
        0 -> if (day) "☀️" else "🌙"
        1 -> if (day) "🌤️" else "🌙"
        2 -> if (day) "⛅" else "☁️"
        3 -> "☁️"
        45, 48 -> "🌫️"
        in 51..57 -> "🌦️"
        in 61..67, in 80..82 -> "🌧️"
        in 95..99 -> "⛈️"
        else -> "☁️"
    }

    fun uvLabel(ctx: Context, uv: Double): String = ctx.getString(
        when {
            uv < 3 -> R.string.uv_low
            uv < 6 -> R.string.uv_moderate
            uv < 8 -> R.string.uv_high
            uv < 11 -> R.string.uv_very_high
            else -> R.string.uv_extreme
        }
    )
}
