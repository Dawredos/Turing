package com.turing.rider.voice

import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import org.webrtc.PeerConnection
import java.net.HttpURLConnection
import java.net.URL

/**
 * Kredensial TURN Cloudflare berumur pendek, diambil dari Worker milik Anda ([WebRtcConfig.TURN_ENDPOINT_URL]).
 * Dipanggil di thread WebRTC (blocking, timeout pendek). Gagal/tidak dikonfigurasi = jatuh ke STUN saja.
 */
object TurnCredentials {
    private const val TAG = "MyTuring-WebRtc"
    private const val REFRESH_AFTER_MS = 6 * 60 * 60 * 1000L // kredensial berlaku 24 jam

    private class Entry(val urls: List<String>, val username: String?, val credential: String?)

    @Volatile private var entries: List<Entry> = emptyList()
    @Volatile private var fetchedAt = 0L

    /** Ambil kredensial baru bila belum ada atau sudah > 6 jam. Aman dipanggil tiap interkom dinyalakan. */
    fun refreshIfNeeded() {
        val url = WebRtcConfig.TURN_ENDPOINT_URL.trim()
        if (url.isEmpty()) return
        val age = SystemClock.elapsedRealtime() - fetchedAt
        if (entries.isNotEmpty() && fetchedAt != 0L && age < REFRESH_AFTER_MS) return
        try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 3_000
                readTimeout = 3_000
                setRequestProperty("X-App-Key", WebRtcConfig.TURN_APP_KEY)
            }
            try {
                if (conn.responseCode != 200) {
                    Log.w(TAG, "TURN: endpoint membalas ${conn.responseCode}; memakai STUN saja")
                    return
                }
                val arr = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONArray("iceServers")
                val list = ArrayList<Entry>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val u = o.get("urls")
                    val urls = if (u is org.json.JSONArray) List(u.length()) { u.getString(it) } else listOf(u.toString())
                    list += Entry(urls, o.optString("username").ifEmpty { null }, o.optString("credential").ifEmpty { null })
                }
                entries = list
                fetchedAt = SystemClock.elapsedRealtime()
                Log.i(TAG, "TURN: kredensial diperbarui (${list.size} entri)")
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "TURN: gagal mengambil kredensial (${e.message}); memakai STUN saja")
        }
    }

    fun iceServers(): List<PeerConnection.IceServer> = entries.map { e ->
        PeerConnection.IceServer.builder(e.urls).apply {
            if (e.username != null) setUsername(e.username)
            if (e.credential != null) setPassword(e.credential)
        }.createIceServer()
    }
}
