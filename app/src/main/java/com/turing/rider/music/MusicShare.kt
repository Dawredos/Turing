package com.turing.rider.music

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import com.turing.rider.service.MusicPlaylists
import com.turing.rider.service.MusicService
import com.turing.rider.service.MusicStateHolder
import com.turing.rider.service.PlaybackMode
import com.turing.rider.service.Track
import com.turing.rider.util.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import kotlin.math.abs
import kotlin.math.max

/**
 * "Dengar bareng": semua rider yang tersambung lewat Interkom (P2P offline ATAU Internet/WebRTC) memutar lagu yang
 * sama secara serempak. Audio TIDAK dialirkan lewat mikrofon: yang dikirim hanya
 *  1. file lagu aslinya (byte per byte, tanpa encode ulang) ke rider yang belum punya, dan
 *  2. perintah kecil (lagu, putar/jeda, posisi) bertanda waktu.
 * Tiap HP memutar file lokalnya sendiri, jadi suaranya murni sama dengan file aslinya.
 *
 * Tanpa jeda saat memutar:
 *  - Lagu berikutnya di antrean dikirim lebih dulu (prefetch) ke semua rider, dengan laju dibatasi supaya suara
 *    interkom tidak terganggu. Saat lagu diketuk, yang dikirim hanya perintah bertanda waktu.
 *  - Semua HP (termasuk yang mengetuk) mulai pada waktu yang sama: sekarang + [lead] (±220-700 ms, mengikuti
 *    kecepatan jaringan). Jam antar-HP disamakan lewat ping/pong ala NTP ([Clock]).
 *  - Selama lagu berjalan, posisi diperiksa tiap 0,5 dtk; selisih > [DRIFT_MS] dikoreksi.
 *
 * Transport diabstraksikan lewat [MusicLink] (Nearby untuk P2P, DataChannel WebRTC untuk Internet).
 * Semua logika berjalan di satu thread ([exec]); pengiriman file di [sendPool].
 */
object MusicShare {
    const val TAG = "MyTuring-Music"

    private const val KIND_CTRL: Byte = 0x10
    private const val KIND_DATA: Byte = 0x11
    private const val DATA_HEADER = 9 // jenis(1) + hash tid(4) + nomor urut(4)
    private const val CHUNK = 15_000
    private const val WINDOW_BYTES = 120_000L
    private const val PREFETCH_PACE_MS = 30L // ±500 KB/dtk; hanya untuk prefetch, agar suara interkom tidak tersendat
    private const val MAX_FILE_BYTES = 80L * 1024 * 1024
    private const val MIN_LEAD_MS = 220L
    private const val MAX_LEAD_MS = 700L
    private const val CUE_WAIT_MS = 450L
    private const val PING_EVERY_MS = 2_500L
    private const val DRIFT_MS = 250L
    private const val DRIFT_COOLDOWN_MS = 4_000L
    private const val SETTLE_MS = 2_500L
    private const val PREFETCH_COUNT = 2

    /** Jalur kirim paket ke rider lain. Implementasi: IntercomService (Nearby / WebRTC). */
    interface MusicLink {
        fun peerIds(): List<String>
        fun nameOf(peerId: String): String
        /** Kirim satu paket (≤ ±16 KB). @return false jika rider tidak bisa dijangkau. */
        fun send(peerId: String, packet: ByteArray): Boolean
        /** Byte yang masih antre ke rider itu (untuk pengaturan laju kirim file). */
        fun backlogBytes(peerId: String): Long
    }

    data class Status(
        val enabled: Boolean = false,
        val linked: Boolean = false,
        val peerCount: Int = 0,
        val title: String? = null,
        val ownerName: String? = null,
        val isOwner: Boolean = false,
        /** nama rider -> persen terkirim */
        val sending: Map<String, Int> = emptyMap(),
        val receivingPercent: Int? = null,
        val note: String? = null
    )

    sealed class Cmd {
        data class Play(val index: Int) : Cmd()
        object Toggle : Cmd()
        object Next : Cmd()
        object Prev : Cmd()
        data class Seek(val posMs: Int) : Cmd()
    }

    private class Src(val tid: String, val name: String, val size: Long, val uri: String)

    private class Session(
        val tid: String,
        val title: String,
        val uri: String,
        /** null = HP ini */
        val ownerPeer: String?,
        var anchorLocal: Long,
        var anchorPos: Int,
        var playing: Boolean
    )

    private class Incoming(
        val peer: String,
        val tid: String,
        val size: Long,
        val part: File,
        val dest: File,
        val out: BufferedOutputStream
    ) {
        val crc = CRC32()
        var received = 0L
        var nextSeq = 0
        var lastPct = -1
    }

    private class Clock {
        private val samples = ArrayDeque<LongArray>() // [rtt, offset]
        fun add(rtt: Long, offset: Long) {
            samples.addLast(longArrayOf(rtt, offset))
            while (samples.size > 8) samples.removeFirst()
        }
        fun offset(): Long? = samples.minByOrNull { it[0] }?.get(1)
        fun rtt(): Long? = samples.minByOrNull { it[0] }?.get(0)
    }

    // ------------------------------------------------------------------ keadaan

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    /** true bila "Dengar bareng" aktif DAN Interkom tersambung: MusicService mengarahkan kontrol ke sini. */
    @Volatile var sharing = false
        private set

    /** true selama MusicService ditahan hidup agar bisa menerima perintah saat aplikasi di latar. */
    @Volatile var standby = false
        private set

    private var app: Context? = null
    private val exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "MyTuring-MusicShare").apply { isDaemon = true } }
    private val sendPool = Executors.newCachedThreadPool { r -> Thread(r, "MyTuring-MusicSend").apply { isDaemon = true } }

    @Volatile private var link: MusicLink? = null
    @Volatile private var enabled = false

    // --- hanya disentuh dari [exec] ---
    private val clocks = HashMap<String, Clock>()
    private val peerHas = HashMap<String, MutableSet<String>>()
    private val offered = HashMap<String, Src>()
    private val cacheFiles = HashMap<String, File>()
    private val cacheUriToTid = HashMap<String, String>()
    private val tidCache = HashMap<String, String?>()
    private val incoming = HashMap<String, Incoming>() // "peer|hash"
    private val requested = HashSet<String>()
    private val sendingKeys = HashSet<String>() // "peer|tid" (diakses juga dari sendPool lewat synchronized)
    private val awaiting = HashSet<String>()
    private var knownPeers = emptySet<String>()
    private var session: Session? = null
    private var pendingPlay: Pair<String, JSONObject>? = null
    private var playToken = 0
    private var cmdFloor = 0L
    private var lastAlignAt = 0L
    private var pingTask: java.util.concurrent.ScheduledFuture<*>? = null
    private var pingSeq = 0

    private val sendingPct = ConcurrentHashMap<String, Int>()

    // ------------------------------------------------------------------ siklus hidup

    fun init(context: Context) {
        if (app != null) return
        val a = context.applicationContext
        app = a
        enabled = AppSettings.musicShare(a)
        exec.execute { guard { cacheDir()?.listFiles()?.forEach { it.delete() } } }
    }

    fun isEnabled(): Boolean = enabled

    fun setEnabled(context: Context, on: Boolean) {
        init(context)
        AppSettings.setMusicShare(context, on)
        enabled = on
        exec.execute {
            guard {
                refreshSharing()
                if (sharing) {
                    broadcast(JSONObject().put("t", "join"))
                    pingBurst()
                }
            }
        }
    }

    /** Dipasang IntercomService saat Interkom aktif (P2P atau Internet). */
    fun attach(l: MusicLink) {
        exec.execute {
            guard {
                link = l
                clocks.clear()
                peerHas.clear()
                knownPeers = emptySet()
                pingTask?.cancel(false)
                pingTask = exec.scheduleWithFixedDelay(Runnable { guard { pingAll() } }, 500, PING_EVERY_MS, TimeUnit.MILLISECONDS)
                refreshSharing()
                onPeersChangedInternal()
            }
        }
    }

    /** Dipanggil saat Interkom berhenti: hentikan sesi, hapus file sementara dan lagunya dari antrean. */
    fun detach() {
        exec.execute {
            guard {
                link = null
                pingTask?.cancel(false)
                pingTask = null
                refreshSharing()
                cleanup()
            }
        }
    }

    /** Daftar rider berubah (dipanggil IntercomService dari callback peers). */
    fun onPeersChanged() = exec.execute { guard { onPeersChangedInternal() } }

    /** Paket masuk dari transport (thread mana pun). */
    fun onPacket(peerId: String, packet: ByteArray) {
        if (packet.isEmpty()) return
        exec.execute { guard { handlePacket(peerId, packet) } }
    }

    /** Dari MusicService: tombol/notifikasi ditekan saat mode bareng aktif. */
    fun request(cmd: Cmd) = exec.execute { guard { doRequest(cmd) } }

    /** Dari MusicService: lagu selesai. Hanya pemilik sesi yang melanjutkan ke lagu berikutnya. */
    fun onTrackCompleted() = exec.execute {
        guard {
            val s = session ?: return@guard
            if (s.ownerPeer != null) return@guard
            s.playing = false
            val st = MusicStateHolder.state.value
            if (st.queue.isEmpty()) return@guard
            val next = if (st.playbackMode == PlaybackMode.REPEAT_ONE) st.index else (st.index + 1) % st.queue.size
            doPlayIndex(next)
        }
    }

    /** Dari MusicService tiap 0,5 dtk saat lagu berjalan: koreksi selisih posisi. */
    fun onPosition(posMs: Int) = exec.execute {
        guard {
            val s = session ?: return@guard
            val now = now()
            if (!s.playing || now < s.anchorLocal + SETTLE_MS || now < lastAlignAt + DRIFT_COOLDOWN_MS) return@guard
            val expected = s.anchorPos + (now - s.anchorLocal).toInt()
            if (abs(posMs - expected) > DRIFT_MS) {
                lastAlignAt = now
                val target = now + 80
                Log.i(TAG, "koreksi drift ${posMs - expected} ms")
                align(target, expected + 80, true)
            }
        }
    }

    // ------------------------------------------------------------------ status & standby

    private fun refreshSharing() {
        val a = app ?: return
        val now = enabled && link != null
        if (now != sharing) {
            sharing = now
            if (now) {
                standby = MusicService.standby(a) // tahan MusicService hidup agar bisa menerima perintah di latar
            } else {
                session = null
                if (standby) {
                    standby = false
                    MusicService.releaseStandby(a)
                }
            }
        }
        publish()
    }

    private fun publish(note: String? = null) {
        val s = session
        val l = link
        _status.update {
            Status(
                enabled = enabled,
                linked = l != null,
                peerCount = l?.peerIds()?.size ?: 0,
                title = s?.title,
                ownerName = s?.ownerPeer?.let { p -> l?.nameOf(p) },
                isOwner = s != null && s.ownerPeer == null,
                sending = HashMap(sendingPct),
                receivingPercent = incoming.values.firstOrNull()?.let { inc -> pct(inc.received, inc.size) },
                note = note
            )
        }
    }

    private fun pct(done: Long, total: Long): Int = if (total <= 0) 0 else (done * 100 / total).toInt().coerceIn(0, 100)

    // ------------------------------------------------------------------ peers & jam

    private fun onPeersChangedInternal() {
        val l = link
        val now = l?.peerIds()?.toSet() ?: emptySet()
        val gone = knownPeers - now
        val fresh = now - knownPeers
        knownPeers = now
        gone.forEach { p ->
            clocks.remove(p)
            peerHas.remove(p)
            awaiting.remove(p)
            incoming.entries.removeAll { (k, v) ->
                (v.peer == p).also { if (it) { closeQuietly(v); v.part.delete() } }
            }
        }
        if (fresh.isNotEmpty() && sharing) {
            fresh.forEach { p -> repeat(4) { i -> exec.schedule(Runnable { guard { ping(p) } }, i * 120L, TimeUnit.MILLISECONDS) } }
            // Pemilik sesi menawarkan lagu yang sedang diputar ke rider baru: ia akan menjawab have/need lalu ikut serempak
            val s = session
            if (s != null && s.ownerPeer == null) offered[s.tid]?.let { sendCue(fresh.toList(), it, prefetch = false) }
        }
        publish()
    }

    private fun pingAll() {
        if (!sharing) return
        link?.peerIds()?.forEach { ping(it) }
    }

    private fun pingBurst() {
        link?.peerIds()?.forEach { p -> repeat(4) { i -> exec.schedule(Runnable { guard { ping(p) } }, i * 120L, TimeUnit.MILLISECONDS) } }
    }

    private fun ping(peer: String) {
        sendCtrl(peer, JSONObject().put("t", "ping").put("i", ++pingSeq).put("c", now()))
    }

    private fun peerOffset(peer: String): Long? = clocks[peer]?.offset()

    /** Waktu [hostAt] di jam [peer] -> jam HP ini. Tanpa sampel jam: pakai perkiraan "sekarang + sisa". */
    private fun toLocal(peer: String, hostAt: Long, fallbackLead: Long): Long {
        val off = peerOffset(peer)
        return if (off != null) hostAt - off else now() + fallbackLead
    }

    private fun lead(): Long {
        val peers = link?.peerIds().orEmpty()
        val worst = peers.maxOfOrNull { clocks[it]?.rtt() ?: 150L } ?: 100L
        return (worst * 3 / 4 + 120).coerceIn(MIN_LEAD_MS, MAX_LEAD_MS)
    }

    private fun now() = SystemClock.elapsedRealtime()

    // ------------------------------------------------------------------ kirim paket kontrol

    private fun sendCtrl(peer: String, json: JSONObject): Boolean {
        val b = json.toString().toByteArray(Charsets.UTF_8)
        val p = ByteArray(b.size + 1)
        p[0] = KIND_CTRL
        System.arraycopy(b, 0, p, 1, b.size)
        return link?.send(peer, p) ?: false
    }

    private fun broadcast(json: JSONObject, only: List<String>? = null) {
        (only ?: link?.peerIds().orEmpty()).forEach { sendCtrl(it, json) }
    }

    // ------------------------------------------------------------------ perintah dari UI / notifikasi

    private fun doRequest(cmd: Cmd) {
        val st = MusicStateHolder.state.value
        when (cmd) {
            is Cmd.Play -> doPlayIndex(cmd.index)
            Cmd.Next -> if (st.queue.isNotEmpty()) doPlayIndex((st.index + 1) % st.queue.size)
            Cmd.Prev -> if (st.queue.isNotEmpty()) {
                if (st.positionMs > 3_000) doSeek(0) else doPlayIndex((st.index - 1 + st.queue.size) % st.queue.size)
            }
            Cmd.Toggle -> {
                val s = session
                if (s == null) {
                    if (st.queue.isNotEmpty()) doPlayIndex(st.index.coerceAtLeast(0))
                } else if (s.playing) doAlign(false, positionNow(s) + lead().toInt())
                else doAlign(true, s.anchorPos)
            }
            is Cmd.Seek -> doSeek(cmd.posMs)
        }
    }

    private fun doSeek(posMs: Int) {
        val s = session ?: return
        doAlign(s.playing, posMs)
    }

    private fun positionNow(s: Session): Int =
        if (s.playing) s.anchorPos + (now() - s.anchorLocal).toInt() else s.anchorPos

    /** Jeda / lanjut / geser: semua HP menyelaraskan diri pada waktu yang sama. */
    private fun doAlign(playing: Boolean, posMs: Int) {
        val target = now() + lead()
        broadcast(JSONObject().put("t", "ctl").put("at", target).put("pos", posMs).put("play", playing))
        align(target, posMs, playing)
    }

    private fun align(target: Long, posMs: Int, playing: Boolean) {
        val a = app ?: return
        val s = session ?: return
        s.anchorLocal = target
        s.anchorPos = posMs
        s.playing = playing
        MusicService.align(a, target, posMs, playing)
        publish()
    }

    private fun doPlayIndex(index: Int) {
        val a = app ?: return
        val queue = MusicStateHolder.state.value.queue
        val track = queue.getOrNull(index) ?: return
        val src = describe(track.uri)
        if (src == null || src.size > MAX_FILE_BYTES) {
            // Tidak bisa dibagikan: tetap putar di HP ini saja
            publish(if (src == null) "unreadable" else "too_big")
            MusicService.playLocal(a, index)
            return
        }
        offered[src.tid] = src
        val peers = link?.peerIds().orEmpty()
        val missing = peers.filter { src.tid !in (peerHas[it] ?: emptySet<String>()) }
        val token = ++playToken
        if (missing.isEmpty()) {
            startPlay(index, src, track.title)
        } else {
            awaiting.clear()
            awaiting.addAll(missing)
            sendCue(missing, src, prefetch = false)
            // Tunggu jawaban have/need sebentar; yang butuh file akan ikut serempak begitu filenya selesai
            exec.schedule(Runnable { guard { if (token == playToken && awaiting.isNotEmpty()) startPlay(index, src, track.title) } },
                CUE_WAIT_MS, TimeUnit.MILLISECONDS)
            pendingStartIndex = index to (src to track.title)
        }
    }

    private var pendingStartIndex: Pair<Int, Pair<Src, String>>? = null

    private fun maybeStartPending() {
        val p = pendingStartIndex ?: return
        if (awaiting.isEmpty()) {
            pendingStartIndex = null
            startPlay(p.first, p.second.first, p.second.second)
        }
    }

    private fun startPlay(index: Int, src: Src, title: String) {
        val a = app ?: return
        pendingStartIndex = null
        awaiting.clear()
        val target = now() + lead()
        session = Session(src.tid, title, src.uri, null, target, 0, true)
        broadcast(
            JSONObject().put("t", "play").put("tid", src.tid).put("title", title).put("at", target).put("pos", 0)
                .put("size", src.size).put("name", src.name)
        )
        MusicService.playScheduled(a, index, target, 0)
        publish()
        prefetchNext(index)
    }

    /** Kirim lagu berikutnya di antrean lebih dulu supaya pindah lagu nanti tanpa menunggu. */
    private fun prefetchNext(index: Int) {
        val queue = MusicStateHolder.state.value.queue
        if (queue.size < 2) return
        for (k in 1..PREFETCH_COUNT) {
            val t = queue.getOrNull((index + k) % queue.size) ?: continue
            val src = describe(t.uri) ?: continue
            if (src.size > MAX_FILE_BYTES) continue
            offered[src.tid] = src
            val needers = link?.peerIds().orEmpty().filter { src.tid !in (peerHas[it] ?: emptySet<String>()) }
            if (needers.isNotEmpty()) sendCue(needers, src, prefetch = true)
        }
    }

    private fun sendCue(peers: List<String>, src: Src, prefetch: Boolean) {
        broadcast(
            JSONObject().put("t", "cue").put("tid", src.tid).put("name", src.name).put("size", src.size)
                .put("pf", if (prefetch) 1 else 0),
            peers
        )
    }

    // ------------------------------------------------------------------ paket masuk

    private fun handlePacket(peer: String, p: ByteArray) {
        when (p[0]) {
            KIND_CTRL -> {
                val json = try {
                    JSONObject(String(p, 1, p.size - 1, Charsets.UTF_8))
                } catch (_: Exception) {
                    return
                }
                handleCtrl(peer, json)
            }
            KIND_DATA -> handleData(peer, p)
        }
    }

    private fun handleCtrl(peer: String, m: JSONObject) {
        when (m.optString("t")) {
            "ping" -> sendCtrl(peer, JSONObject().put("t", "pong").put("c", m.optLong("c")).put("s", now()))
            "pong" -> {
                val t3 = now()
                val c = m.optLong("c")
                val rtt = t3 - c
                if (rtt in 0..3_000) {
                    val offset = m.optLong("s") - (c + rtt / 2)
                    clocks.getOrPut(peer) { Clock() }.add(rtt, offset)
                }
            }
            "join" -> if (sharing) {
                val s = session
                if (s != null && s.ownerPeer == null) offered[s.tid]?.let { sendCue(listOf(peer), it, prefetch = false) }
            }
            "cue" -> if (sharing) onCue(peer, m)
            "have" -> {
                val tid = m.optString("tid")
                peerHas.getOrPut(peer) { HashSet() }.add(tid)
                awaiting.remove(peer)
                maybeStartPending()
                // Rider ini baru siap untuk lagu yang sedang diputar: ajak ikut serempak dari posisi sekarang
                val s = session
                if (s != null && s.ownerPeer == null && s.tid == tid) sendAnchorTo(peer, s)
            }
            "need" -> {
                val tid = m.optString("tid")
                awaiting.remove(peer)
                maybeStartPending()
                offered[tid]?.let { startSend(peer, it, urgent = m.optInt("u", 1) == 1) }
            }
            "fbegin" -> if (sharing) onFileBegin(peer, m)
            "fend" -> onFileEnd(peer, m)
            "fabort" -> {
                val tid = m.optString("tid")
                requested.remove(tid)
            }
            "play" -> if (sharing) onPlay(peer, m)
            "ctl" -> if (sharing) onCtl(peer, m)
        }
    }

    private fun sendAnchorTo(peer: String, s: Session) {
        val target = now() + lead()
        val pos = if (s.playing) s.anchorPos + (target - s.anchorLocal).toInt() else s.anchorPos
        sendCtrl(
            peer,
            JSONObject().put("t", "play").put("tid", s.tid).put("title", s.title).put("at", target).put("pos", pos)
                .put("paused", if (s.playing) 0 else 1)
        )
    }

    private fun onCue(peer: String, m: JSONObject) {
        val tid = m.optString("tid")
        if (tid.isEmpty()) return
        if (findLocal(tid) != null) {
            sendCtrl(peer, JSONObject().put("t", "have").put("tid", tid))
        } else if (requested.add(tid)) {
            sendCtrl(peer, JSONObject().put("t", "need").put("tid", tid).put("u", if (m.optInt("pf") == 1) 0 else 1))
        } else {
            // Sudah diminta: jika filenya sedang datang, jawaban "have" menyusul otomatis
        }
    }

    private fun onPlay(peer: String, m: JSONObject) {
        val tid = m.optString("tid")
        val pos = m.optInt("pos")
        val target = toLocal(peer, m.optLong("at"), 150L)
        if (target < cmdFloor - 1_000 && m.optInt("paused", 0) == 0 && session?.tid == tid) return // perintah usang
        val uri = findLocal(tid)
        if (uri == null) {
            pendingPlay = peer to m
            if (requested.add(tid)) sendCtrl(peer, JSONObject().put("t", "need").put("tid", tid).put("u", 1))
            publish()
            return
        }
        pendingPlay = null
        applyPlay(peer, tid, m.optString("title").ifBlank { "Lagu bersama" }, uri, target, pos, m.optInt("paused", 0) == 1)
    }

    private fun applyPlay(peer: String, tid: String, title: String, uri: String, target: Long, pos: Int, paused: Boolean) {
        val a = app ?: return
        cmdFloor = max(cmdFloor, target)
        val track = Track(uri, title)
        MusicStateHolder.addTracks(listOf(track))
        val index = MusicStateHolder.state.value.queue.indexOfFirst { it.uri == uri }
        if (index < 0) return
        session = Session(tid, title, uri, peer, target, pos, !paused)
        if (paused) {
            MusicService.playScheduled(a, index, target, pos)
            exec.schedule(Runnable { guard { align(now() + 400, pos, false) } }, 600, TimeUnit.MILLISECONDS)
        } else {
            MusicService.playScheduled(a, index, target, pos)
        }
        publish()
    }

    private fun onCtl(peer: String, m: JSONObject) {
        val s = session ?: return
        val target = toLocal(peer, m.optLong("at"), 150L)
        cmdFloor = max(cmdFloor, target)
        align(target, m.optInt("pos"), m.optBoolean("play"))
        lastAlignAt = now()
        s.anchorLocal = target
    }

    // ------------------------------------------------------------------ kirim file

    private fun startSend(peer: String, src: Src, urgent: Boolean) {
        val key = "$peer|${src.tid}"
        synchronized(sendingKeys) { if (!sendingKeys.add(key)) return }
        val name = link?.nameOf(peer) ?: "Rider"
        sendPool.execute {
            try {
                sendFile(peer, src, name, urgent)
            } catch (e: Exception) {
                Log.w(TAG, "kirim file gagal ke $peer: ${e.message}")
                exec.execute { guard { sendCtrl(peer, JSONObject().put("t", "fabort").put("tid", src.tid)) } }
            } finally {
                synchronized(sendingKeys) { sendingKeys.remove(key) }
                sendingPct.remove(name)
                exec.execute { guard { publish() } }
            }
        }
    }

    private fun sendFile(peer: String, src: Src, name: String, urgent: Boolean) {
        val a = app ?: return
        val l = link ?: return
        val input = a.contentResolver.openInputStream(Uri.parse(src.uri)) ?: error("tidak bisa membuka file")
        input.use { ins ->
            // Dikirim langsung dari thread ini (bukan lewat exec) supaya urutannya tetap sebelum potongan data
            sendCtrl(peer, JSONObject().put("t", "fbegin").put("tid", src.tid).put("size", src.size).put("name", src.name))
            val crc = CRC32()
            val buf = ByteArray(CHUNK)
            val hash = src.tid.hashCode()
            var seq = 0
            var sent = 0L
            var lastPct = -1
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                crc.update(buf, 0, n)
                var waited = 0
                while ((link?.backlogBytes(peer) ?: 0L) > WINDOW_BYTES) {
                    Thread.sleep(8)
                    waited += 8
                    if (waited > 20_000 || link == null || peer !in l.peerIds()) error("jaringan macet")
                }
                val pkt = ByteBuffer.allocate(DATA_HEADER + n).put(KIND_DATA).putInt(hash).putInt(seq).put(buf, 0, n).array()
                if (!l.send(peer, pkt)) error("rider terputus")
                sent += n
                seq++
                val pc = pct(sent, src.size)
                if (pc != lastPct) {
                    lastPct = pc
                    sendingPct[name] = pc
                    if (pc % 5 == 0) exec.execute { guard { publish() } }
                }
                if (!urgent) Thread.sleep(PREFETCH_PACE_MS)
            }
            val crcVal = crc.value
            val total = sent
            sendCtrl(peer, JSONObject().put("t", "fend").put("tid", src.tid).put("size", total).put("crc", crcVal))
        }
    }

    // ------------------------------------------------------------------ terima file

    private fun onFileBegin(peer: String, m: JSONObject) {
        val tid = m.optString("tid")
        val size = m.optLong("size")
        val name = m.optString("name")
        if (tid.isEmpty() || size <= 0 || size > MAX_FILE_BYTES) return
        val dir = cacheDir() ?: return
        val ext = name.substringAfterLast('.', "mp3").take(5).filter { it.isLetterOrDigit() }.ifEmpty { "mp3" }
        val base = Integer.toHexString(tid.hashCode())
        val dest = File(dir, "$base.$ext")
        val part = File(dir, "$base.$ext.part")
        incoming.remove("$peer|${tid.hashCode()}")?.let { closeQuietly(it); it.part.delete() }
        val out = try {
            BufferedOutputStream(FileOutputStream(part), 64 * 1024)
        } catch (_: Exception) {
            sendCtrl(peer, JSONObject().put("t", "fabort").put("tid", tid))
            return
        }
        incoming["$peer|${tid.hashCode()}"] = Incoming(peer, tid, size, part, dest, out)
        publish()
    }

    private fun handleData(peer: String, p: ByteArray) {
        if (p.size <= DATA_HEADER) return
        val bb = ByteBuffer.wrap(p, 1, 8)
        val hash = bb.int
        val seq = bb.int
        val key = "$peer|$hash"
        val inc = incoming[key] ?: return
        if (seq != inc.nextSeq) {
            // Urutan rusak (seharusnya tidak terjadi di jalur andal): batalkan, rider akan meminta ulang saat dibutuhkan
            abortIncoming(key, inc)
            return
        }
        try {
            inc.out.write(p, DATA_HEADER, p.size - DATA_HEADER)
        } catch (_: Exception) {
            abortIncoming(key, inc)
            return
        }
        inc.crc.update(p, DATA_HEADER, p.size - DATA_HEADER)
        inc.received += p.size - DATA_HEADER
        inc.nextSeq++
        val pc = pct(inc.received, inc.size)
        if (pc != inc.lastPct && pc % 5 == 0) {
            inc.lastPct = pc
            publish()
        }
    }

    private fun onFileEnd(peer: String, m: JSONObject) {
        val tid = m.optString("tid")
        val key = "$peer|${tid.hashCode()}"
        val inc = incoming.remove(key) ?: return
        closeQuietly(inc)
        val ok = inc.received == m.optLong("size") && inc.crc.value == m.optLong("crc")
        if (!ok) {
            inc.part.delete()
            requested.remove(tid)
            Log.w(TAG, "file rusak dari $peer (diterima ${inc.received}), dibuang")
            publish("corrupt")
            return
        }
        inc.dest.delete()
        if (!inc.part.renameTo(inc.dest)) {
            inc.part.delete()
            requested.remove(tid)
            return
        }
        cacheFiles[tid] = inc.dest
        cacheUriToTid[Uri.fromFile(inc.dest).toString()] = tid
        requested.remove(tid)
        sendCtrl(peer, JSONObject().put("t", "have").put("tid", tid))
        publish()
        // Balasan "have" di atas membuat pemilik sesi mengirim posisi terbaru, sehingga kita ikut serempak
        if (pendingPlay?.second?.optString("tid") == tid) pendingPlay = null
    }

    private fun abortIncoming(key: String, inc: Incoming) {
        incoming.remove(key)
        closeQuietly(inc)
        inc.part.delete()
        requested.remove(inc.tid)
        sendCtrl(inc.peer, JSONObject().put("t", "fabort").put("tid", inc.tid))
        publish("corrupt")
    }

    private fun closeQuietly(inc: Incoming) {
        try { inc.out.close() } catch (_: Exception) { }
    }

    // ------------------------------------------------------------------ file lokal

    private fun cacheDir(): File? = app?.let { File(it.cacheDir, "musicshare").apply { mkdirs() } }

    /** URI file lagu dengan identitas [tid] di HP ini (hasil terima atau koleksi sendiri), atau null. */
    private fun findLocal(tid: String): String? {
        cacheFiles[tid]?.takeIf { it.exists() }?.let { return Uri.fromFile(it).toString() }
        val tracks = MusicStateHolder.state.value.queue + MusicPlaylists.lists.value.flatMap { it.tracks }
        for (t in tracks) if (tidOfUri(t.uri) == tid) return t.uri
        return null
    }

    private fun tidOfUri(uri: String): String? {
        cacheUriToTid[uri]?.let { return it }
        if (tidCache.containsKey(uri)) return tidCache[uri]
        val tid = describe(uri)?.tid
        tidCache[uri] = tid
        return tid
    }

    /** Identitas lagu = ukuran + nama tanpa ekstensi; sama di semua HP yang memiliki file yang sama. */
    private fun describe(uriStr: String): Src? {
        cacheUriToTid[uriStr]?.let { tid ->
            val f = cacheFiles[tid] ?: return null
            return Src(tid, f.name, f.length(), uriStr)
        }
        val a = app ?: return null
        val u = Uri.parse(uriStr)
        var name: String? = null
        var size = -1L
        try {
            if (u.scheme == "file") {
                val f = File(u.path ?: return null)
                name = f.name
                size = f.length()
            } else {
                a.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                    if (it.moveToFirst()) {
                        name = it.getString(0)
                        size = if (it.isNull(1)) -1L else it.getLong(1)
                    }
                }
                if (size <= 0) {
                    size = a.contentResolver.openAssetFileDescriptor(u, "r")?.use { it.length } ?: -1L
                }
            }
        } catch (_: Exception) {
            return null
        }
        val n = name ?: return null
        if (size <= 0) return null
        val tid = "$size|${n.substringBeforeLast('.').lowercase()}"
        return Src(tid, n, size, uriStr)
    }

    // ------------------------------------------------------------------ bersih-bersih

    private fun cleanup() {
        val a = app ?: return
        incoming.values.forEach { closeQuietly(it); it.part.delete() }
        incoming.clear()
        requested.clear()
        awaiting.clear()
        pendingStartIndex = null
        pendingPlay = null
        peerHas.clear()
        offered.clear()
        playToken++
        val dir = cacheDir()
        val prefix = dir?.let { Uri.fromFile(it).toString() }
        val st = MusicStateHolder.state.value
        val playingCache = prefix != null && st.current?.uri?.startsWith(prefix) == true
        if (playingCache) MusicService.stop(a)
        if (prefix != null) {
            MusicStateHolder.update {
                val keep = queue.filterNot { it.uri.startsWith(prefix) }
                val cur = current?.takeIf { !it.uri.startsWith(prefix) }
                copy(queue = keep, index = if (cur != null) keep.indexOf(cur) else if (keep.isEmpty()) -1 else 0)
            }
        }
        dir?.listFiles()?.forEach { it.delete() }
        cacheFiles.clear()
        cacheUriToTid.clear()
        session = null
        sendingPct.clear()
        publish()
    }

    private inline fun guard(block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            Log.w(TAG, "galat tak terduga: ${e.message}", e)
        }
    }
}
