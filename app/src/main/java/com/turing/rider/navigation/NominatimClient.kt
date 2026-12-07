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

    private val reverseCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Hasil cache untuk [p] (dibulatkan 0,05° ~ 5 km) bila sudah pernah dicari; null bila belum / tidak ada. */
    fun cachedName(p: GeoPoint): String? = reverseCache[cacheKey(p)]

    private fun cacheKey(p: GeoPoint) = String.format(Locale.US, "%.2f,%.2f", Math.round(p.latitude * 20) / 20.0, Math.round(p.longitude * 20) / 20.0)

    /**
     * Nama daerah (kota/kabupaten) untuk titik [p], mis. "Tanggamus". Null bila tidak ada nama (laut, hutan, dll).
     * Kebijakan Nominatim: maksimal 1 permintaan/detik; pemanggil wajib memberi jeda antar-permintaan.
     * Memblokir: panggil dari Dispatchers.IO.
     */
    @Throws(IOException::class)
    fun reverse(p: GeoPoint): String? {
        reverseCache[cacheKey(p)]?.let { return it }
        val url = URL(
            String.format(
                Locale.US, "%s/reverse?format=jsonv2&zoom=10&addressdetails=1&accept-language=id&lat=%.5f&lon=%.5f",
                RoutingConfig.NOMINATIM_BASE_URL, p.latitude, p.longitude
            )
        )
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", RoutingConfig.USER_AGENT)
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
            val o = org.json.JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val a = o.optJSONObject("address") ?: return null
            val raw = listOf("city", "town", "county", "municipality", "state_district", "state")
                .firstNotNullOfOrNull { k -> a.optString(k).takeIf { it.isNotBlank() } } ?: return null
            val name = raw.removePrefix("Kabupaten ").removePrefix("Kab. ").removePrefix("Kota ").trim()
            if (name.isNotEmpty()) reverseCache[cacheKey(p)] = name
            return name.ifEmpty { null }
        } finally {
            conn.disconnect()
        }
    }
}
