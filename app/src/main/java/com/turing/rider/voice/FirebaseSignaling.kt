package com.turing.rider.voice

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.min

/**
 * Kanal signaling WebRTC lewat Firebase Realtime Database (REST + Server-Sent Events, tanpa SDK).
 * Tidak ada audio yang lewat sini: hanya SDP offer/answer dan ICE candidate.
 *
 * Struktur data (di bawah `rooms/<kode>/webrtc`, sudah tercakup Rules di README):
 *   peers/<riderId>          = {n: nama, s: id sesi, t: waktu server}   (kehadiran + detak 15 dtk)
 *   msg/<riderId-tujuan>/<push-id> = {f: pengirim, ss: sesi pengirim, ty: offer|answer|ice, d, m, i, ts}
 *
 * Pesan dihapus penerima segera setelah dibaca, jadi data yang tersimpan hanya beberapa KB.
 *
 * Semua callback [Listener] dipanggil dari thread jaringan; pemanggil harus memindahkannya ke
 * thread kerjanya sendiri.
 */
internal class FirebaseSignaling(
    baseUrl: String,
    room: String,
    private val selfId: String,
    private val listener: Listener
) {
    interface Listener {
        /** Status aliran kehadiran (true = tersambung ke Firebase). */
        fun onConnectionChanged(connected: Boolean)
        /** Daftar lengkap rider di rombongan (setiap kali aliran tersambung/tersambung ulang). */
        fun onPeersSnapshot(peers: Map<String, JSONObject>)
        /** Satu rider masuk/berubah ([node] != null) atau keluar ([node] == null). */
        fun onPeerChanged(id: String, node: JSONObject?)
        /** Pesan signaling untuk kita, berurutan menurut waktu kirim. */
        fun onMessage(key: String, msg: JSONObject)
    }

    private val root = "${baseUrl.trim().trimEnd('/')}/rooms/$room/webrtc"

    @Volatile private var running = false
    private val sender = Executors.newSingleThreadExecutor { Thread(it, "MyTuring-Signal-Send").apply { isDaemon = true } }
    private val streams = ArrayList<SseStream>(2)

    fun start() {
        if (running) return
        running = true
        streams += SseStream("$root/peers.json", reportsState = true, onEvent = ::handlePeers)
        streams += SseStream("$root/msg/$selfId.json", reportsState = false, onEvent = ::handleInbox)
        streams.forEach { it.start() }
    }

    /** Tutup aliran, hapus kehadiran kita dari database, lalu matikan thread pengirim. */
    fun stop() {
        if (!running) return
        running = false
        streams.forEach { it.close() }
        streams.clear()
        submit { http("DELETE", "$root/peers/$selfId.json?print=silent", null) }
        submit { http("DELETE", "$root/msg/$selfId.json?print=silent", null) }
        sender.shutdown() // tugas yang sudah antre (DELETE di atas) tetap dijalankan
    }

    /**
     * Umumkan kehadiran (juga berfungsi sebagai detak). Jika [onServerTime] diisi, jawaban server dibaca
     * untuk mendapatkan jam server (dipakai menyaring rider "hantu" tanpa terpengaruh jam ponsel).
     */
    fun announce(name: String, session: String, onServerTime: ((Long) -> Unit)?) = submit {
        val body = JSONObject()
            .put("n", name)
            .put("s", session)
            .put("t", JSONObject().put(".sv", "timestamp"))
            .toString()
        if (onServerTime == null) {
            http("PUT", "$root/peers/$selfId.json?print=silent", body)
        } else {
            val sent = System.currentTimeMillis()
            val reply = http("PUT", "$root/peers/$selfId.json", body)
            val received = System.currentTimeMillis()
            val t = JSONObject(reply).optLong("t", 0L)
            if (t > 0) onServerTime(t - (sent + received) / 2) // selisih jam server - jam ponsel
        }
    }

    /** Kirim satu pesan ke rider [to]. Urutan kirim terjaga (satu thread). */
    fun send(to: String, msg: JSONObject) = submit {
        http("POST", "$root/msg/$to.json?print=silent", msg.toString())
    }

    fun deleteMessage(key: String) = submit {
        http("DELETE", "$root/msg/$selfId/$key.json?print=silent", null)
    }

    // ---------------------------------------------------------------- penanganan event

    private fun handlePeers(event: String, path: String, data: Any?) {
        if (path == "/") {
            val obj = data as? JSONObject
            if (event == "put") {
                val map = HashMap<String, JSONObject>()
                obj?.keys()?.forEach { id -> obj.optJSONObject(id)?.let { map[id] = it } }
                listener.onPeersSnapshot(map)
            } else if (obj != null) { // patch: gabungkan perubahan anak
                obj.keys().forEach { id -> listener.onPeerChanged(id, obj.optJSONObject(id)) }
            }
            return
        }
        val parts = path.trim('/').split('/')
        if (parts.size == 1) listener.onPeerChanged(parts[0], data as? JSONObject)
    }

    private fun handleInbox(event: String, path: String, data: Any?) {
        if (path == "/") {
            val obj = data as? JSONObject ?: return
            obj.keys().asSequence().sorted().forEach { key -> // push-id Firebase berurut waktu
                obj.optJSONObject(key)?.let { listener.onMessage(key, it) }
            }
            return
        }
        val parts = path.trim('/').split('/')
        if (parts.size == 1) (data as? JSONObject)?.let { listener.onMessage(parts[0], it) }
    }

    // ---------------------------------------------------------------- HTTP

    private fun submit(block: () -> Unit) {
        try {
            sender.execute {
                try { block() } catch (_: Exception) { /* jaringan putus: detak/maintenance berikutnya memulihkan */ }
            }
        } catch (_: RejectedExecutionException) { }
    }

    @Throws(IOException::class)
    private fun http(method: String, url: String, body: String?): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 10_000
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            return if (code == 204) "" else conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /** Satu koneksi SSE Firebase yang menyambung ulang sendiri dengan jeda bertahap 1 -> 8 dtk. */
    private inner class SseStream(
        private val url: String,
        private val reportsState: Boolean,
        private val onEvent: (event: String, path: String, data: Any?) -> Unit
    ) : Thread("MyTuring-Signal-SSE") {

        @Volatile private var conn: HttpURLConnection? = null

        init { isDaemon = true }

        override fun run() {
            var backoff = 1_000L
            while (running) {
                try {
                    val c = (URL(url).openConnection() as HttpURLConnection).apply {
                        setRequestProperty("Accept", "text/event-stream")
                        connectTimeout = 8_000
                        readTimeout = 70_000 // Firebase mengirim keep-alive tiap ±30 dtk
                    }
                    conn = c
                    if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
                    if (reportsState) listener.onConnectionChanged(true)
                    backoff = 1_000L
                    readEvents(c)
                } catch (_: Exception) {
                    // putus / timeout: sambung ulang di bawah
                } finally {
                    conn?.disconnect()
                    conn = null
                }
                if (reportsState) listener.onConnectionChanged(false)
                if (!running) break
                try { sleep(backoff) } catch (_: InterruptedException) { break }
                backoff = min(backoff * 2, 8_000L)
            }
        }

        private fun readEvents(c: HttpURLConnection) {
            c.inputStream.bufferedReader().use { r ->
                var event = ""
                val data = StringBuilder()
                while (running) {
                    val line = r.readLine() ?: break
                    when {
                        line.startsWith("event:") -> event = line.substring(6).trim()
                        line.startsWith("data:") -> data.append(line.substring(5).trim())
                        line.isEmpty() -> {
                            if (event == "cancel" || event == "auth_revoked") return
                            if ((event == "put" || event == "patch") && data.isNotEmpty()) {
                                try {
                                    val o = JSONObject(data.toString())
                                    val d = o.opt("data").takeIf { it != JSONObject.NULL }
                                    onEvent(event, o.optString("path", "/"), d)
                                } catch (_: Exception) { /* event rusak: abaikan */ }
                            }
                            event = ""
                            data.setLength(0)
                        }
                    }
                }
            }
        }

        fun close() {
            try { conn?.disconnect() } catch (_: Exception) { }
            interrupt()
        }
    }
}
