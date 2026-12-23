package com.turing.rider.hotspot

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Server Interkom Hotspot di sisi Host (murni JVM).
 *
 *  - Autentikasi challenge-response HMAC-SHA256: token pairing tidak pernah dikirim di kabel.
 *    Setelah lolos, klien menerima resumeKey untuk reconnect tanpa QR baru (token boleh sudah kedaluwarsa).
 *  - Relay bintang: satu frame audio klien dienkode SEKALI lalu dibagikan ke semua penerima (O(N) kirim, tanpa salin per klien).
 *  - Tiap klien punya antrean kirim berprioritas ([Outbox]); klien lambat hanya kehilangan frame audio-nya sendiri.
 *  - Jumlah klien TIDAK dikunci ke angka tertentu: [maxClients] hanyalah batas pengaman yang bisa diatur.
 */
class HotspotServer(
    private val room: String,
    private val hostId: String,
    private val hostName: String,
    private val listener: Listener,
    private val maxClients: Int = DEFAULT_MAX_CLIENTS,
    private val tokenTtlMs: Long = DEFAULT_TOKEN_TTL_MS,
    private val log: (String) -> Unit = {}
) {
    interface Listener {
        /** Daftar klien (tanpa Host) berubah. Dipanggil berurutan dari thread koneksi. */
        fun onClientsChanged(clients: List<HsPeer>)
        fun onAudio(srcId: String, pcm: ByteArray)
        fun onLocation(srcId: String, data: ByteArray)
        fun onChat(srcId: String, data: ByteArray)
        fun onMusic(srcId: String, data: ByteArray)
        /** Status baterai seorang klien (tambahan; boleh diabaikan). */
        fun onStatus(srcId: String, batteryPct: Int, charging: Boolean) {}
        /** RTT Host<->tiap klien (ms), tiap ±2 dtk. Klien yang belum terukur tidak disertakan. */
        fun onRtts(rtts: Map<String, Int>) {}
    }

    private inner class Conn(val socket: Socket) {
        @Volatile var id = ""
        @Volatile var name = ""
        @Volatile var lastRx = System.nanoTime()
        @Volatile var closed = false
        @Volatile var rttMs = -1L
        val outbox = Outbox()

        fun close() {
            if (closed) return
            closed = true
            outbox.close()
            try { socket.close() } catch (_: IOException) { }
        }
    }

    private val lock = Any()
    private val publishLock = Any()
    private val conns = LinkedHashMap<String, Conn>()       // dijaga [lock]
    @Volatile private var snapshot: List<Conn> = emptyList()
    private val byId = ConcurrentHashMap<String, Conn>()

    @Volatile private var running = false
    private var server: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var watchdog: ScheduledExecutorService? = null

    @Volatile private var token = HsProto.newSecret()
    @Volatile private var tokenExpiresAt = System.currentTimeMillis() + tokenTtlMs
    private val resumeKeys = ConcurrentHashMap<String, String>()
    private class Fails(var count: Int, var since: Long)
    private val fails = ConcurrentHashMap<String, Fails>()

    // ---------------------------------------------------------------- kontrol

    /** @return port TCP yang dipakai. [bind] null = semua antarmuka (autentikasi tetap wajib). */
    @Synchronized
    fun start(bind: InetAddress? = null): Int {
        check(!running) { "server sudah berjalan" }
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(bind, 0), 64)
        server = ss
        running = true
        watchdog = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "HS-Watchdog").apply { isDaemon = true } }
            .also { it.scheduleWithFixedDelay({ sweep() }, 2, 2, TimeUnit.SECONDS) }
        acceptThread = thread(name = "HS-Accept", isDaemon = true) { acceptLoop(ss) }
        log("server mulai di port ${ss.localPort}")
        return ss.localPort
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        try { server?.close() } catch (_: IOException) { }
        watchdog?.shutdownNow()
        val all = synchronized(lock) { conns.values.toList().also { conns.clear(); snapshot = emptyList(); byId.clear() } }
        all.forEach { it.close() }
        resumeKeys.clear()
        server = null
        acceptThread = null
        watchdog = null
        publishRoster(emptyList())
    }

    fun currentToken(): String = token
    fun tokenExpiry(): Long = tokenExpiresAt

    /** Token baru (token lama langsung tidak berlaku untuk pairing baru; rider yang sudah masuk memakai resumeKey). */
    fun refreshToken(): String {
        token = HsProto.newSecret()
        tokenExpiresAt = System.currentTimeMillis() + tokenTtlMs
        return token
    }

    fun clientCount(): Int = snapshot.size
    fun droppedAudioFrames(): Long = snapshot.sumOf { it.outbox.droppedAudio.get() }

    // ---------------------------------------------------------------- kirim dari Host

    fun sendAudio(pcm: ByteArray) {
        val l = snapshot
        if (l.isEmpty()) return
        val f = HsProto.frame(HsProto.T_AUDIO, HsProto.str(hostId), pcm)
        for (c in l) c.outbox.putAudio(f)
    }

    fun sendLocation(data: ByteArray) {
        val l = snapshot
        if (l.isEmpty()) return
        val f = HsProto.frame(HsProto.T_LOCATION, HsProto.str(hostId), data)
        for (c in l) c.outbox.putAudio(f) // jalur prioritas-sedang; lokasi kecil dan boleh menggantikan yang lama
    }

    fun sendChat(destId: String, data: ByteArray): Boolean {
        val c = byId[destId] ?: return false
        return c.outbox.putControl(HsProto.frame(HsProto.T_CHAT, HsProto.str(hostId), data))
    }

    fun sendMusic(destId: String, data: ByteArray): Boolean {
        val c = byId[destId] ?: return false
        return c.outbox.putControl(HsProto.frame(HsProto.T_MUSIC, HsProto.str(hostId), data), music = true)
    }

    fun musicBacklog(destId: String): Long = byId[destId]?.outbox?.musicBytes ?: 0L

    /** Kirim status baterai Host ke semua klien. */
    fun sendStatus(batteryPct: Int, charging: Boolean) {
        val l = snapshot
        if (l.isEmpty()) return
        val f = HsProto.frame(HsProto.T_STATUS, HsProto.str(hostId), byteArrayOf(batteryPct.coerceIn(0, 100).toByte(), if (charging) 1 else 0))
        for (c in l) c.outbox.putControl(f)
    }

    /** RTT terakhir (ms) tiap klien yang sudah terukur. */
    fun rtts(): Map<String, Int> =
        snapshot.filter { it.rttMs >= 0 }.associate { it.id to it.rttMs.coerceAtMost(0xFFFE).toInt() }

    fun peerIds(): List<String> = snapshot.map { it.id }

    // ---------------------------------------------------------------- terima

    private fun acceptLoop(ss: ServerSocket) {
        while (running) {
            val s = try { ss.accept() } catch (e: IOException) { if (running) log("accept gagal: ${e.message}"); break }
            try {
                s.tcpNoDelay = true
                s.keepAlive = true
            } catch (_: Exception) { }
            thread(name = "HS-Conn", isDaemon = true) { handle(s) }
        }
    }

    private fun handle(socket: Socket) {
        val conn = Conn(socket)
        var registered = false
        val ip = socket.inetAddress?.hostAddress ?: "?"
        try {
            if (isBlocked(ip)) { socket.close(); return }
            socket.soTimeout = HsProto.AUTH_TIMEOUT_MS
            val din = DataInputStream(BufferedInputStream(socket.getInputStream(), 16 * 1024))
            val out = socket.getOutputStream()

            val nonce = HsProto.randomBytes(16)
            out.write(HsProto.frame(HsProto.T_CHALLENGE, nonce, HsProto.str(room), HsProto.u8(HsProto.VERSION)))
            out.flush()

            val f = HsProto.readFrame(din)
            if (f.type != HsProto.T_AUTH) { fail(out, HsProto.FAIL_PROTO, ip, count = true); return }
            val r = Rd(f.body)
            val mode = r.u8()
            val rid = r.str()
            val name = r.str().take(MAX_NAME)
            val mac = r.bytes(32)

            if (rid.isBlank() || rid == hostId || rid.length > 64) { fail(out, HsProto.FAIL_PROTO, ip, count = true); return }
            val secret = when (mode) {
                HsProto.MODE_TOKEN -> if (System.currentTimeMillis() <= tokenExpiresAt) token else null
                HsProto.MODE_RESUME -> resumeKeys[rid]
                else -> null
            }
            if (secret == null || !HsProto.constEq(mac, HsProto.mac(secret, nonce, rid, room))) {
                fail(out, HsProto.FAIL_TOKEN, ip, count = true); return
            }
            fails.remove(ip)

            conn.id = rid
            conn.name = name.ifBlank { "Rider" }
            val old: Conn?
            synchronized(lock) {
                if (!conns.containsKey(rid) && conns.size >= maxClients) {
                    old = null
                    fail(out, HsProto.FAIL_FULL, ip, count = false); return
                }
                old = conns.put(rid, conn)
                byId[rid] = conn
                snapshot = conns.values.toList()
            }
            registered = true
            old?.let { it.close() }   // reconnect rider yang sama: koneksi lama diganti

            val resume = resumeKeys.getOrPut(rid) { HsProto.newSecret() }
            out.write(HsProto.frame(HsProto.T_AUTH_OK, HsProto.str(hostId), HsProto.str(hostName), HsProto.str(resume)))
            out.flush()
            socket.soTimeout = 0
            conn.lastRx = System.nanoTime()

            thread(name = "HS-Write-$rid", isDaemon = true) { writeLoop(conn) }
            publishRoster()
            log("rider masuk: $rid (${conn.name}), total ${snapshot.size}")

            while (running && !conn.closed) {
                val fr = HsProto.readFrame(din)
                conn.lastRx = System.nanoTime()
                try { dispatch(conn, fr) } catch (e: RuntimeException) { log("paket rusak dari $rid: ${e.message}") }
            }
        } catch (e: IOException) {
            // putus normal / timeout watchdog
        } catch (e: RuntimeException) {
            log("koneksi $ip error: ${e.message}")
        } finally {
            conn.close()
            if (registered) {
                var changed = false
                synchronized(lock) {
                    if (conns[conn.id] === conn) {
                        conns.remove(conn.id); byId.remove(conn.id)
                        snapshot = conns.values.toList(); changed = true
                    }
                }
                if (changed) { publishRoster(); log("rider keluar: ${conn.id}, sisa ${snapshot.size}") }
            }
        }
    }

    private fun dispatch(c: Conn, f: HsProto.Frame) {
        when (f.type) {
            HsProto.T_PING -> c.outbox.putUrgent(HsProto.frame(HsProto.T_PONG, f.body))
            HsProto.T_PONG -> {
                val raw = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - Rd(f.body).i64())
                val prev = c.rttMs
                c.rttMs = if (prev < 0) raw else (prev * 7 + raw * 3) / 10 // rata-rata bergerak: tidak meloncat
            }
            HsProto.T_STATUS -> {
                val r = Rd(f.body)
                val pct = r.u8().coerceIn(0, 100)
                val chg = r.u8() != 0
                listener.onStatus(c.id, pct, chg)
                val l = snapshot
                if (l.size >= 2) {
                    val out = HsProto.frame(HsProto.T_STATUS, HsProto.str(c.id), byteArrayOf(pct.toByte(), if (chg) 1 else 0))
                    for (o in l) if (o !== c) o.outbox.putControl(out)
                }
            }
            HsProto.T_AUDIO -> {
                listener.onAudio(c.id, f.body)
                relay(HsProto.T_AUDIO, c, f.body, audio = true)
            }
            HsProto.T_LOCATION -> {
                listener.onLocation(c.id, f.body)
                relay(HsProto.T_LOCATION, c, f.body, audio = true)
            }
            HsProto.T_CHAT, HsProto.T_MUSIC -> {
                val r = Rd(f.body)
                val dest = r.str()
                val data = r.rest()
                val music = f.type == HsProto.T_MUSIC
                if (dest == hostId) {
                    if (music) listener.onMusic(c.id, data) else listener.onChat(c.id, data)
                } else {
                    byId[dest]?.outbox?.putControl(HsProto.frame(f.type, HsProto.str(c.id), data), music)
                }
            }
        }
    }

    /** Bingkai dibuat sekali lalu dibagikan ke semua penerima selain pengirim. */
    private fun relay(type: Byte, from: Conn, data: ByteArray, audio: Boolean) {
        val l = snapshot
        if (l.size < 2) return
        val f = HsProto.frame(type, HsProto.str(from.id), data)
        for (c in l) if (c !== from) c.outbox.putAudio(f)
    }

    private fun writeLoop(c: Conn) {
        try {
            val out = c.socket.getOutputStream()
            while (!c.closed) {
                val b = c.outbox.take() ?: break
                out.write(b)
            }
        } catch (_: IOException) {
        } finally {
            c.close()
        }
    }

    private fun publishRoster(forceClients: List<HsPeer>? = null) {
        synchronized(publishLock) {
            val l = snapshot
            val clients = forceClients ?: l.map { HsPeer(it.id, it.name) }
            val host = HsPeer(hostId, hostName)
            for (c in l) {
                val others = ArrayList<HsPeer>(clients.size)
                others += host
                clients.forEach { if (it.id != c.id) others += it }
                c.outbox.putControl(HsProto.roster(others))
            }
            listener.onClientsChanged(clients)
        }
    }

    /** Putuskan koneksi yang sunyi lebih dari [HsProto.DEAD_AFTER_MS] (klien mengirim ping tiap 2 dtk). */
    private fun sweep() {
        val now = System.nanoTime()
        val limit = TimeUnit.MILLISECONDS.toNanos(HsProto.DEAD_AFTER_MS)
        for (c in snapshot) if (now - c.lastRx > limit) { log("timeout: ${c.id}"); c.close() }
        publishQuality(now)
    }

    /** Ping tiap klien (untuk RTT) lalu siarkan tabel RTT ke semua klien agar mereka bisa menilai jalur ke rider lain. */
    private fun publishQuality(now: Long) {
        val l = snapshot
        if (l.isEmpty()) return
        val ping = HsProto.frame(HsProto.T_PING, HsProto.i64(now))
        for (c in l) c.outbox.putUrgent(ping)
        val known = l.filter { it.rttMs >= 0 }
        listener.onRtts(known.associate { it.id to it.rttMs.coerceAtMost(0xFFFE).toInt() })
        if (l.size < 2) return
        val parts = ArrayList<ByteArray>(l.size * 2 + 1)
        parts += byteArrayOf((l.size shr 8).toByte(), l.size.toByte())
        for (c in l) {
            parts += HsProto.str(c.id)
            val v = if (c.rttMs < 0) 0xFFFF else c.rttMs.coerceAtMost(0xFFFE).toInt()
            parts += byteArrayOf((v shr 8).toByte(), v.toByte())
        }
        val q = HsProto.frame(HsProto.T_QUALITY, *parts.toTypedArray())
        for (c in l) c.outbox.putControl(q)
    }

    // ---------------------------------------------------------------- anti tebak token

    private fun isBlocked(ip: String): Boolean {
        val f = fails[ip] ?: return false
        val now = System.currentTimeMillis()
        if (now - f.since > FAIL_WINDOW_MS) { fails.remove(ip); return false }
        return f.count >= MAX_FAILS
    }

    private fun fail(out: java.io.OutputStream, reason: String, ip: String, count: Boolean) {
        if (count) {
            val now = System.currentTimeMillis()
            val f = fails.getOrPut(ip) { Fails(0, now) }
            synchronized(f) { if (now - f.since > FAIL_WINDOW_MS) { f.count = 0; f.since = now }; f.count++ }
        }
        try { out.write(HsProto.frame(HsProto.T_AUTH_FAIL, HsProto.str(reason))); out.flush() } catch (_: IOException) { }
    }

    companion object {
        /** Batas pengaman (bukan klaim kapasitas). Kapasitas nyata bergantung perangkat Host; lihat laporan uji. */
        const val DEFAULT_MAX_CLIENTS = 32
        const val DEFAULT_TOKEN_TTL_MS = 10 * 60_000L
        private const val MAX_NAME = 48
        private const val MAX_FAILS = 5
        private const val FAIL_WINDOW_MS = 60_000L
    }
}
