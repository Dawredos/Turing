package com.turing.rider.hotspot

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Klien Interkom Hotspot (murni JVM). Satu koneksi TCP ke Host; Host me-relay ke rider lain.
 *
 * Reconnect otomatis dengan backoff 0,4 dtk .. 4 dtk. Setelah sekali lolos autentikasi, klien menyimpan resumeKey
 * dari Host sehingga sambung ulang tetap berhasil walau token pairing di QR sudah kedaluwarsa.
 * Pembuat soket disuntikkan ([socketProvider]) supaya di Android soket diikat ke jaringan Wi-Fi hotspot
 * (Network.socketFactory), bukan ke jaringan seluler.
 */
class HotspotClient(
    private val selfId: String,
    private val selfName: String,
    private val listener: Listener,
    private val log: (String) -> Unit = {},
    private val connectTimeoutMs: Int = 4_000
) {
    enum class State { IDLE, CONNECTING, CONNECTED, RECONNECTING, FAILED }

    interface Listener {
        fun onState(state: State, detail: String?)
        /** Daftar rider lain di room (termasuk Host), tanpa diri sendiri. */
        fun onRoster(peers: List<HsPeer>)
        fun onAudio(srcId: String, pcm: ByteArray)
        fun onLocation(srcId: String, data: ByteArray)
        fun onChat(srcId: String, data: ByteArray)
        fun onMusic(srcId: String, data: ByteArray)
        /** Status baterai rider lain (tambahan; boleh diabaikan). */
        fun onStatus(srcId: String, batteryPct: Int, charging: Boolean) {}
        /** RTT Host<->tiap klien lain (ms) menurut Host, tiap ±2 dtk. */
        fun onPeerRtts(rtts: Map<String, Int>) {}
    }

    @Volatile private var running = false
    private var supervisor: Thread? = null
    @Volatile private var socket: Socket? = null
    @Volatile private var outbox: Outbox? = null
    @Volatile private var roster: Set<String> = emptySet()
    @Volatile private var resumeKey: String? = null
    @Volatile var hostId: String = ""
        private set
    @Volatile var rttMs: Long = -1
        private set
    @Volatile private var state = State.IDLE
    @Volatile var reconnects = 0
        private set

    val isConnected: Boolean get() = state == State.CONNECTED

    @Synchronized
    fun start(pairing: HsPairing, hostProvider: () -> String?, socketProvider: () -> Socket = { Socket() }) {
        if (running) return
        running = true
        supervisor = thread(name = "HS-Client", isDaemon = true) { superviseLoop(pairing, hostProvider, socketProvider) }
    }

    @Synchronized
    fun stop() {
        running = false
        closeSession()
        supervisor?.interrupt()
        supervisor = null
        setState(State.IDLE, null)
        roster = emptySet()
    }

    // ---------------------------------------------------------------- kirim

    fun sendAudio(pcm: ByteArray) {
        outbox?.putAudio(HsProto.frame(HsProto.T_AUDIO, pcm))
    }

    fun sendLocation(data: ByteArray) {
        outbox?.putAudio(HsProto.frame(HsProto.T_LOCATION, data))
    }

    fun sendChat(destId: String, data: ByteArray): Boolean {
        if (destId !in roster) return false
        return outbox?.putControl(HsProto.frame(HsProto.T_CHAT, HsProto.str(destId), data)) ?: false
    }

    /** Kirim status baterai kita ke semua rider (di-relay Host). */
    fun sendStatus(batteryPct: Int, charging: Boolean) {
        outbox?.putControl(HsProto.frame(HsProto.T_STATUS, byteArrayOf(batteryPct.coerceIn(0, 100).toByte(), if (charging) 1 else 0)))
    }

    fun sendMusic(destId: String, data: ByteArray): Boolean {
        if (destId !in roster) return false
        return outbox?.putControl(HsProto.frame(HsProto.T_MUSIC, HsProto.str(destId), data), music = true) ?: false
    }

    /** Byte musik yang masih antre ke Host (satu-satunya hop yang bisa diukur klien). */
    fun musicBacklog(): Long = outbox?.musicBytes ?: 0L

    fun peerIds(): List<String> = roster.toList()

    fun droppedAudioFrames(): Long = outbox?.droppedAudio?.get() ?: 0L

    // ---------------------------------------------------------------- supervisor

    private enum class Outcome { DROPPED, REJECTED }

    private fun superviseLoop(p: HsPairing, hostProvider: () -> String?, socketProvider: () -> Socket) {
        var backoff = BACKOFF_MIN_MS
        var first = true
        var useToken = true
        while (running) {
            setState(if (first) State.CONNECTING else State.RECONNECTING, null)
            val host = hostProvider()?.takeIf { it.isNotBlank() } ?: p.host.takeIf { it.isNotBlank() }
            var outcome = Outcome.DROPPED
            var failReason: String? = null
            if (host != null) {
                try {
                    val r = runSession(p, host, socketProvider, if (useToken && resumeKey == null) HsProto.MODE_TOKEN else HsProto.MODE_RESUME)
                    outcome = r.first; failReason = r.second
                    if (r.third) backoff = BACKOFF_MIN_MS   // pernah tersambung: mulai backoff dari awal
                } catch (e: IOException) {
                    log("sesi putus: ${e.message}")
                } catch (e: RuntimeException) {
                    log("sesi error: ${e.message}")
                }
            }
            if (!running) break
            if (outcome == Outcome.REJECTED) {
                if (failReason == HsProto.FAIL_TOKEN && resumeKey != null) {
                    // resumeKey ditolak (Host dimulai ulang): coba token QR sekali lagi sebelum menyerah
                    resumeKey = null
                    useToken = true
                    continue
                }
                setState(State.FAILED, failReason)
                break
            }
            first = false
            reconnects++
            try { Thread.sleep(backoff) } catch (_: InterruptedException) { break }
            backoff = minOf(backoff * 2, BACKOFF_MAX_MS)
        }
    }

    /** @return (hasil, alasan-penolakan, apakah sempat tersambung) */
    private fun runSession(
        p: HsPairing, host: String, socketProvider: () -> Socket, mode: Int
    ): Triple<Outcome, String?, Boolean> {
        val s = socketProvider()
        socket = s
        var connected = false
        try {
            s.tcpNoDelay = true
            s.keepAlive = true
            s.connect(InetSocketAddress(host, p.port), connectTimeoutMs)
            s.soTimeout = HsProto.AUTH_TIMEOUT_MS
            val din = DataInputStream(BufferedInputStream(s.getInputStream(), 16 * 1024))
            val out = s.getOutputStream()

            val ch = HsProto.readFrame(din)
            if (ch.type != HsProto.T_CHALLENGE) throw IOException("bukan Host Turing")
            val cr = Rd(ch.body)
            val nonce = cr.bytes(16)
            val room = cr.str()
            if (room != p.room) return Triple(Outcome.REJECTED, HsProto.FAIL_ROOM, false)

            val secret = if (mode == HsProto.MODE_RESUME) resumeKey ?: p.token else p.token
            val effMode = if (mode == HsProto.MODE_RESUME && resumeKey != null) HsProto.MODE_RESUME else HsProto.MODE_TOKEN
            out.write(
                HsProto.frame(
                    HsProto.T_AUTH, HsProto.u8(effMode), HsProto.str(selfId), HsProto.str(selfName),
                    HsProto.mac(secret, nonce, selfId, room)
                )
            )
            out.flush()

            val resp = HsProto.readFrame(din)
            if (resp.type == HsProto.T_AUTH_FAIL) return Triple(Outcome.REJECTED, Rd(resp.body).str(), false)
            if (resp.type != HsProto.T_AUTH_OK) throw IOException("balasan tidak dikenal")
            val rr = Rd(resp.body)
            hostId = rr.str()
            rr.str() // nama host (dipakai lewat roster)
            resumeKey = rr.str()

            s.soTimeout = 0
            val ob = Outbox()
            outbox = ob
            connected = true
            val lastRx = LongArray(1) { System.nanoTime() }
            val session = SessionTimers(s, ob, lastRx)
            session.start()
            setState(State.CONNECTED, null)
            try {
                while (running) {
                    val f = HsProto.readFrame(din)
                    lastRx[0] = System.nanoTime()
                    try { dispatch(f) } catch (e: RuntimeException) { log("paket rusak: ${e.message}") }
                }
            } finally {
                session.stop()
            }
            return Triple(Outcome.DROPPED, null, true)
        } finally {
            outbox?.close()
            outbox = null
            roster = emptySet()
            try { s.close() } catch (_: IOException) { }
            if (socket === s) socket = null
            if (connected && running) listener.onRoster(emptyList())
        }
    }

    /** Thread penulis, pengirim ping, dan pengawas diam-lama untuk satu sesi. */
    private inner class SessionTimers(val s: Socket, val ob: Outbox, val lastRx: LongArray) {
        @Volatile private var alive = true
        private var writer: Thread? = null
        private var pinger: Thread? = null

        fun start() {
            writer = thread(name = "HS-ClientWrite", isDaemon = true) {
                try {
                    val out = s.getOutputStream()
                    while (alive) { out.write(ob.take() ?: break) }
                } catch (_: IOException) {
                } finally { try { s.close() } catch (_: IOException) { } }
            }
            pinger = thread(name = "HS-ClientPing", isDaemon = true) {
                try {
                    while (alive) {
                        ob.putUrgent(HsProto.frame(HsProto.T_PING, HsProto.i64(System.nanoTime())))
                        Thread.sleep(HsProto.PING_EVERY_MS)
                        val idle = System.nanoTime() - lastRx[0]
                        if (idle > TimeUnit.MILLISECONDS.toNanos(HsProto.DEAD_AFTER_MS)) {
                            log("Host tidak merespons, putuskan")
                            try { s.close() } catch (_: IOException) { }
                            break
                        }
                    }
                } catch (_: InterruptedException) { }
            }
        }

        fun stop() {
            alive = false
            ob.close()
            pinger?.interrupt()
        }
    }

    private fun dispatch(f: HsProto.Frame) {
        when (f.type) {
            HsProto.T_ROSTER -> {
                val list = HsProto.parseRoster(f.body)
                roster = list.map { it.id }.toSet()
                listener.onRoster(list)
            }
            HsProto.T_PING -> outbox?.putUrgent(HsProto.frame(HsProto.T_PONG, f.body))
            HsProto.T_PONG -> {
                val sent = Rd(f.body).i64()
                rttMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - sent)
            }
            HsProto.T_STATUS -> {
                val r = Rd(f.body)
                val src = r.str()
                listener.onStatus(src, r.u8().coerceIn(0, 100), r.u8() != 0)
            }
            HsProto.T_QUALITY -> {
                val r = Rd(f.body)
                val n = (r.u8() shl 8) or r.u8()
                val m = HashMap<String, Int>()
                repeat(n) {
                    val id = r.str()
                    val v = (r.u8() shl 8) or r.u8()
                    if (v != 0xFFFF) m[id] = v
                }
                listener.onPeerRtts(m)
            }
            HsProto.T_AUDIO, HsProto.T_LOCATION, HsProto.T_CHAT, HsProto.T_MUSIC -> {
                val r = Rd(f.body)
                val src = r.str()
                val data = r.rest()
                when (f.type) {
                    HsProto.T_AUDIO -> listener.onAudio(src, data)
                    HsProto.T_LOCATION -> listener.onLocation(src, data)
                    HsProto.T_CHAT -> listener.onChat(src, data)
                    else -> listener.onMusic(src, data)
                }
            }
        }
    }

    private fun closeSession() {
        try { socket?.close() } catch (_: IOException) { }
        outbox?.close()
    }

    private fun setState(s: State, detail: String?) {
        state = s
        listener.onState(s, detail)
    }

    private companion object {
        const val BACKOFF_MIN_MS = 400L
        const val BACKOFF_MAX_MS = 4_000L
    }
}
