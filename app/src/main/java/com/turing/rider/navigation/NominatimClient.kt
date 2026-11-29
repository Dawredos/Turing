package com.turing.rider.navigation

import org.json.JSONArray
import org.osmdroid.util.GeoPoint
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** Pencarian tempat lewat Nominatim (OpenStreetMap). Memblokir: panggil dari Dispatchers.IO. */
object NominatimClient {

    @Throws(IOException::class)
    fun search(query: String, near: GeoPoint?): List<Place> {
        val q = URLEncoder.encode(query, "UTF-8")
        val bias = if (near != null) {
            // Utamakan hasil di sekitar lokasi pengguna (±1,5°), tanpa membatasi.
            String.format(
                Locale.US, "&viewbox=%.4f,%.4f,%.4f,%.4f",
                near.longitude - 1.5, near.latitude + 1.5, near.longitude + 1.5, near.latitude - 1.5
            )
        } else ""
        val url = URL("${RoutingConfig.NOMINATIM_BASE_URL}/search?format=jsonv2&limit=6&accept-language=id&q=$q$bias")

        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", RoutingConfig.USER_AGENT)
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONArray(body)
            val out = ArrayList<Place>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val display = o.optString("display_name")
                val name = o.optString("name").ifBlank { display.substringBefore(',') }
                out += Place(
                    name = name,
                    address = display,
                    point = GeoPoint(o.getString("lat").toDouble(), o.getString("lon").toDouble())
                )
            }
            return out
        } finally {
            conn.disconnect()
        }
    }
}
