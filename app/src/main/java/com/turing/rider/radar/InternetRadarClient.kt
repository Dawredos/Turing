package com.turing.rider.radar

import com.turing.rider.navigation.RoutingConfig
import com.turing.rider.social.ChatPacket
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

/**
 * Sinkronisasi hemat data lewat REST Firebase Realtime Database (tanpa SDK).
 * Satu rombongan = satu path `rooms/<kode>`; tiap rider menulis satu node kecil (±100 byte).
 * Semua fungsi memblokir: panggil dari Dispatchers.IO.
 */
class InternetRadarClient(baseUrl: String) {

    private val base = baseUrl.trim().trimEnd('/')

    val isConfigured: Boolean get() = base.startsWith("https://")

    @Volatile private var clockOffsetMs = 0L // jam server - jam ponsel

    @Throws(IOException::class)
    fun push(room: String, riderId: String, name: String, color: Int, fix: RadarFix) {
        val json = JSONObject()
            .put("n", name)
            .put("c", color)
            .put("la", Math.round(fix.lat * 1e6) / 1e6)
            .put("lo", Math.round(fix.lon * 1e6) / 1e6)
            .put("b", fix.bearing.roundToInt())
            .put("s", (fix.speedMs * 3.6f).roundToInt())
            .put("t", fix.timeMs)
        if (fix.sos) json.put("sos", 1) // PUT menimpa node, jadi SOS hilang otomatis saat dimatikan
        val body = json.toString()
        request("PUT", "$base/rooms/$room/$riderId.json?print=silent", body)
    }

    /** Ambil posisi semua rider di [room] selain [selfId]. */
    @Throws(IOException::class)
    fun pull(room: String, selfId: String): List<Friend> {
        val text = request("GET", "$base/rooms/$room.json", null).trim()
        if (text.isEmpty() || text == "null") return emptyList()
        val root = JSONObject(text)
        val now = System.currentTimeMillis()
        val out = ArrayList<Friend>(root.length())
        for (id in root.keys()) {
            if (id == selfId) continue
            val o = root.optJSONObject(id) ?: continue
            if (!o.has("la") || !o.has("lo")) continue
            val sentAt = o.optLong("t", now)
            out += Friend(
                id = "net:$id",
                name = o.optString("n", "Rider").ifBlank { "Rider" },
                color = o.optInt("c", 0).let { if (it != 0) it else RadarPalette.forId(id) },
                lat = o.getDouble("la"),
                lon = o.getDouble("lo"),
                bearing = o.optInt("b", -1).toFloat(),
                speedKmh = o.optInt("s", 0),
                updatedAt = minOf(sentAt, now), // jam ponsel pengirim bisa sedikit berbeda
                sos = o.optInt("sos", 0) == 1
            )
        }
        return out
    }

    @Throws(IOException::class)
    fun leave(room: String, riderId: String) {
        request("DELETE", "$base/rooms/$room/$riderId.json?print=silent", null)
    }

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

    @Throws(IOException::class)
    fun sendChat(to: String, p: ChatPacket) {
        request("PUT", "$base/chats/$to/${p.id}.json?print=silent", p.toJson())
    }

    @Throws(IOException::class)
    fun fetchInbox(me: String): List<ChatPacket> {
        val text = request("GET", "$base/chats/$me.json", null).trim()
        if (text.isEmpty() || text == "null") return emptyList()
        val root = JSONObject(text)
        return root.keys().asSequence()
            .mapNotNull { k -> root.optJSONObject(k)?.let { ChatPacket.parse(it.toString()) } }
            .sortedBy { it.ts }.toList()
    }

    @Throws(IOException::class)
    fun ackChat(me: String, ids: List<String>) {
        ids.forEach { request("DELETE", "$base/chats/$me/$it.json?print=silent", null) }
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
