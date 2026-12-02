package com.turing.rider.radar

import com.turing.rider.navigation.RoutingConfig
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Klien REST Firebase Realtime Database (tanpa SDK), kini HANYA untuk presence (`beat` / `presence`) yang dipakai
 * ChatRepository. Posisi radar tidak lewat sini lagi: lihat [RoomLocationSync] (SDK, realtime).
 * Semua fungsi memblokir: panggil dari Dispatchers.IO.
 */
class InternetRadarClient(baseUrl: String) {

    private val base = baseUrl.trim().trimEnd('/')

    val isConfigured: Boolean get() = base.startsWith("https://")

    @Volatile private var clockOffsetMs = 0L // jam server - jam ponsel

    /** Detak kehadiran memakai waktu server Firebase, jadi bebas selisih jam antar-ponsel. */
    @Throws(IOException::class)
    fun beat(riderId: String, name: String) {
        val body = JSONObject().put("n", name).put("t", JSONObject().put(".sv", "timestamp")).toString()
        request("PUT", "$base/presence/$riderId.json?print=silent", body)
    }

    /** @return riderId -> waktu terakhir terlihat (jam ponsel ini). */
    @Throws(IOException::class)
    fun presence(ids: List<String>): Map<String, Long> {
        val out = HashMap<String, Long>()
        for (id in ids) {
            val t = request("GET", "$base/presence/$id/t.json", null).trim().toLongOrNull() ?: continue
            out[id] = t - clockOffsetMs
        }
        return out
    }

    private fun request(method: String, url: String, body: String?): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", RoutingConfig.USER_AGENT)
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            conn.getHeaderFieldDate("Date", 0L).takeIf { it > 0 }?.let { clockOffsetMs = it - System.currentTimeMillis() }
            if (code !in 200..299) throw IOException("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
