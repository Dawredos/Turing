package com.turing.rider.navigation

import org.json.JSONObject
import org.osmdroid.util.GeoPoint
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Klien rute OSRM. Fungsi bersifat memblokir: panggil dari Dispatchers.IO. */
object OsrmClient {

    @Throws(IOException::class)
    fun route(from: GeoPoint, to: GeoPoint): RouteResult {
        val url = URL(
            String.format(
                Locale.US,
                "%s/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson&steps=false&alternatives=false",
                RoutingConfig.OSRM_BASE_URL,
                from.longitude, from.latitude, to.longitude, to.latitude
            )
        )
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", RoutingConfig.USER_AGENT)
            setRequestProperty("Accept", "application/json")
        }
        try {
            // OSRM membalas 400 + {"code":"NoRoute"} jika rute tidak ada; baca isi galatnya.
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = try { JSONObject(body) } catch (e: Exception) { throw IOException("HTTP $code") }

            val status = json.optString("code")
            if (status != "Ok") throw IOException(status.ifBlank { "HTTP $code" })

            val route = json.getJSONArray("routes").getJSONObject(0)
            val coords = route.getJSONObject("geometry").getJSONArray("coordinates")
            val points = ArrayList<GeoPoint>(coords.length())
            for (i in 0 until coords.length()) {
                val c = coords.getJSONArray(i)
                points.add(GeoPoint(c.getDouble(1), c.getDouble(0))) // GeoJSON: [lon, lat]
            }
            if (points.size < 2) throw IOException("NoRoute")
            return RouteResult(points, route.getDouble("distance"), route.getDouble("duration"))
        } finally {
            conn.disconnect()
        }
    }
}
