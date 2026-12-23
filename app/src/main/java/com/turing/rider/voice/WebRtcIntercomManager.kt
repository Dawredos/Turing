package com.turing.rider.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.SystemClock
import android.util.Log
import com.turing.rider.audio.BoostScale
import com.turing.rider.p2p.Peer
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import com.turing.rider.audio.AudioRouting
import com.turing.rider.awareness.PeerQuality
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Pengaturan WebRTC Interkom Internet. Tanpa server sendiri: STUN publik Google + signaling Firebase. */
object WebRtcConfig {
    /** STUN publik gratis (NAT traversal). Cukup untuk NAT yang "ramah"; lihat catatan TURN di bawah. */
    val STUN_URLS = listOf(
        "stun:stun.l.google.com:19302",
        "stun:stun1.l.google.com:19302",
        "stun:stun2.l.google.com:19302"
    )

    /**
     * Opsional: TURN (relay) sebagai cadangan jika dua ponsel di balik NAT simetris/CGNAT yang tidak bisa
     * ditembus STUN. Kosong = murni STUN (gratis, 100% serverless). Contoh isi:
     * TurnServer("turn:host:443?transport=tcp", "user", "pass")
     */
    data class TurnServer(val url: String, val username: String, val credential: String)
    // ExpressTURN (mode Free). Secret Key dari dashboard TIDAK dipakai dan jangan ditaruh di aplikasi.
    private const val EXPRESS_USER = "000000002111555563"
    private const val EXPRESS_PASS = "soV8Env7HjFYt0TcGEDQfbEIgJY="
    val TURN_SERVERS: List<TurnServer> = listOf(
        TurnServer("turn:free.expressturn.com:3478", EXPRESS_USER, EXPRESS_PASS),
        TurnServer("turn:free.expressturn.com:3478?transport=tcp", EXPRESS_USER, EXPRESS_PASS)
    )

    /**
     * TURN Cloudflare (disarankan): URL Worker yang membuat kredensial berumur pendek (lihat cloudflare-worker/turn-worker.js).
     * Kosong = tidak dipakai. [TURN_APP_KEY] harus sama dengan variabel APP_KEY di Worker.
     */
    const val TURN_ENDPOINT_URL = ""
    const val TURN_APP_KEY = ""

    /** Batas atas bitrate Opus yang diumumkan di SDP. Bitrate aktual diatur per mode: [AudioQualityMode.sendBitrateBps]. */
    const val OPUS_CEILING_BPS = 64_000

    /** Signaling putus lebih lama dari ini (dan belum ada audio P2P) = status GAGAL. */
    internal const val SIGNALING_FAIL_MS = 15_000L
    /** Jumlah koneksi rider yang gagal berturut-turut (tanpa pernah tersambung) sebelum status GAGAL. */
    internal const val MAX_LINK_FAILURES = 2
    /** Mode STABIL: kehilangan paket per jendela 5 dtk yang memicu penambahan buffer, dan langkahnya (detik). */
    internal const val LOSS_RAISE_PACKETS = 5L
    internal const val JITTER_STEP_S = 0.25

    internal const val HEARTBEAT_MS = 15_000L
    internal const val PRESENCE_TTL_MS = 45_000L
    internal const val MESSAGE_TTL_MS = 30_000L
    internal const val MAINTENANCE_MS = 5_000L
    internal const val STATS_MS = 250L
    internal const val CONNECT_TIMEOUT_MS = 25_000L
    internal const val DISCONNECT_GRACE_MS = 8_000L
}

/**
 * Interkom Internet 100% serverless: audio WebRTC peer-to-peer (Opus + DTLS-SRTP), signaling lewat
 * Firebase Realtime Database ([FirebaseSignaling]).
 *
 * Topologi mesh: tiap pasang rider punya satu PeerConnection. Rider ber-id LEBIH BESAR selalu yang
 * mengirim offer, jadi tidak pernah terjadi tabrakan offer (glare) dan tidak perlu server penengah.
 *
 * Mikrofon dan speaker dikelola WebRTC (JavaAudioDeviceModule): jangan jalankan AudioEngine
 * bersamaan dengan kelas ini (keduanya membutuhkan mikrofon).
 *
 * Threading: seluruh logika berjalan di satu thread internal; [Listener] dipanggil dari thread itu.
 * Semua fungsi publik aman dipanggil dari thread mana pun dan tidak memblokir.
 */
class WebRtcIntercomManager(
    context: Context,
    private val room: String,
    private val selfId: String,
    private val selfName: String,
    private val listener: Listener
) : FirebaseSignaling.Listener {

    interface Listener {
        /** true = tersambung ke Firebase (signaling). Audio P2P tetap berjalan walau ini terputus. */
        fun onSignalingChanged(connected: Boolean)
        /** Rider yang audionya benar-benar sudah tersambung langsung P2P. */
        fun onPeersChanged(peers: List<Peer>)
        /** Status sambungan ke ruang: Menyambung / Tersambung / Gagal (UI menawarkan Coba lagi). */
        fun onNetStatus(status: NetStatus)
        fun onActivity(transmitting: Boolean, incoming: Boolean)
        fun onError(message: String)
        /** Paket "Dengar bareng" dari rider [peerId] (format "net:<id>", sama dengan Peer.id). Dipanggil dari thread WebRTC. */
        fun onMusicPacket(peerId: String, data: ByteArray) {}
        /** Saluran data musik ke seorang rider terbuka atau tertutup. */
        fun onMusicChannelChanged() {}
        /** Kualitas jalur ke tiap rider (kunci "net:<id>"), dari RTT + packet loss WebRTC, tiap siklus statistik. */
        fun onPeerQuality(qualities: Map<String, PeerQuality>) {}
        /** Status baterai rider lain (kunci "net:<id>"). */
        fun onPeerStatus(peerId: String, batteryPct: Int, charging: Boolean) {}
        /** Saluran status ke seorang rider terbuka: kirim ulang status kita. */
        fun onStatusChannelOpen() {}
    }

    private data class PeerInfo(val id: String, val name: String, val session: String, val ts: Long)

    private class Link(
        val peerId: String,
        val name: String,
        val remoteSession: String,
        val pc: PeerConnection
    ) {
        val createdAt = SystemClock.elapsedRealtime()
        var remoteReady = false
        val pendingIce = ArrayList<IceCandidate>()
        var remoteTrack: AudioTrack? = null
        var sender: RtpSender? = null
        var receiver: RtpReceiver? = null
        var everConnected = false
        var lostPackets = 0L
        var lostAtLastCheck = 0L
        // kualitas koneksi (terpisah dari penghitung jitter di atas)
        var qLost = 0L
        var qRecv = 0L
        @Volatile var rttMs = -1L
        @Volatile var lossPct = 0f
        var disconnectedAt = 0L
        var closed = false
        var lastInEnergy = -1.0
        var lastOutEnergy = -1.0
        @Volatile var state = PeerConnection.PeerConnectionState.NEW
        @Volatile var inActive = false
        @Volatile var outActive = false
    }

    private val appContext = context.applicationContext
    private val signaling = FirebaseSignaling(room, selfId, this)
    private val session = ByteArray(4).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

    private val exec = Executors.newSingleThreadScheduledExecutor { Thread(it, "MyTuring-WebRtc") }

    // --- hanya disentuh dari thread [exec] ---
    private var started = false
    private var stopped = false
    private var factory: PeerConnectionFactory? = null
    private var adm: JavaAudioDeviceModule? = null
    private var routing: WebRtcRouting? = null
    private val routeListener: () -> Unit = { post { routing?.let { AudioRouting.applyTo(it) } } }
    private var audioSource: AudioSource? = null
    private var localTrack: AudioTrack? = null
    private var clockReady = false
    private var clockOffset = 0L
    private val presence = HashMap<String, PeerInfo>()
    private val links = HashMap<String, Link>()
    private val seenKeys = LinkedHashSet<String>()
    private val deferred = ArrayList<Pair<String, JSONObject>>()
    @Volatile private var lastPeers: List<Peer> = emptyList()
    private val musicChannels = ConcurrentHashMap<String, DataChannel>()
    private val statusChannels = ConcurrentHashMap<String, DataChannel>()
    private var incomingUntil = 0L
    private var transmitUntil = 0L
    private var lastTx = false
    private var lastIn = false
    private var errorReported = false
    private var signalingUp = false
    private var signalingUpSince = 0L
    private var signalingDownSince = 0L
    private var linkFailures = 0
    private var lastStatus: NetStatus? = null
    private var jitterTarget = 0.0
    private var cleanWindows = 0

    @Volatile private var audioMode = AudioQualityMode.DEFAULT
    @Volatile private var muted = false
    @Volatile private var boostPercent = BoostScale.DEFAULT_PERCENT

    // ---------------------------------------------------------------- API publik

    fun start() = post { doStart() }

    // ---- "Dengar bareng": saluran data (SCTP) per rider, dipakai untuk perintah putar + file lagu ----

    /** Rider yang saluran musiknya terbuka (format Peer.id: "net:<id>"). Aman dipanggil dari thread mana pun. */
    fun musicPeerIds(): List<String> =
        musicChannels.entries.filter { it.value.state() == DataChannel.State.OPEN }.map { "net:${it.key}" }

    fun musicNameOf(peerKey: String): String = lastPeers.firstOrNull { it.id == peerKey }?.name ?: "Rider"

    /** @return false jika saluran belum terbuka / penuh. [data] sebaiknya <= 16 KB. */
    fun sendMusic(peerKey: String, data: ByteArray): Boolean {
        val ch = musicChannels[peerKey.removePrefix("net:")] ?: return false
        return try {
            ch.state() == DataChannel.State.OPEN && ch.send(DataChannel.Buffer(ByteBuffer.wrap(data), true))
        } catch (_: Throwable) {
            false
        }
    }

    fun musicBacklog(peerKey: String): Long =
        try { musicChannels[peerKey.removePrefix("net:")]?.bufferedAmount() ?: 0L } catch (_: Throwable) { 0L }

    private fun attachMusicChannel(link: Link, ch: DataChannel) {
        musicChannels[link.peerId] = ch
        val key = "net:${link.peerId}"
        ch.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                Log.i(TAG, "[$room] saluran musik $key: ${ch.state()}")
                listener.onMusicChannelChanged()
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                if (!buffer.binary) return
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                listener.onMusicPacket(key, bytes)
            }
        })
    }

    // ---- status ringan (baterai) lewat saluran data "status" per rider ----

    /** Kirim status baterai ke semua rider yang saluran statusnya terbuka. */
    fun sendStatus(batteryPct: Int, charging: Boolean) {
        val bytes = byteArrayOf(STATUS_MAGIC, batteryPct.coerceIn(0, 100).toByte(), if (charging) 1 else 0)
        for (ch in statusChannels.values) {
            try {
                if (ch.state() == DataChannel.State.OPEN) ch.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), true))
            } catch (_: Throwable) { }
        }
    }

    private fun attachStatusChannel(link: Link, ch: DataChannel) {
        statusChannels[link.peerId] = ch
        val key = "net:${link.peerId}"
        ch.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                if (ch.state() == DataChannel.State.OPEN) listener.onStatusChannelOpen()
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                if (!buffer.binary) return
                val b = ByteArray(buffer.data.remaining())
                buffer.data.get(b)
                if (b.size >= 3 && b[0] == STATUS_MAGIC) {
                    listener.onPeerStatus(key, (b[1].toInt() and 0xFF).coerceIn(0, 100), b[2].toInt() != 0)
                }
            }
        })
    }

    fun stop() = post { doStop() }

    fun setMuted(value: Boolean) {
        muted = value
        post { localTrack?.setEnabled(!value) }
    }

    /** Ganti mode kualitas seketika, tanpa menyambung ulang. */
    fun setAudioMode(mode: AudioQualityMode) {
        audioMode = mode
        post {
            jitterTarget = mode.minJitterDelayS
            cleanWindows = 0
            links.values.forEach(::applyAudioMode)
        }
    }

    /** Penguat 0..300% (sama dengan slider di UI). Digital gain pada suara rider lain, maksimal +20 dB. */
    fun setBoostPercent(percent: Int) {
        boostPercent = percent.coerceIn(0, BoostScale.MAX_PERCENT)
        post { links.values.forEach(::applyGain) }
    }

    // ---------------------------------------------------------------- siklus hidup

    private fun doStart() {
        if (started || stopped) return
        started = true
        try {
            if (!factoryInitialized) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(appContext).createInitializationOptions()
                )
                factoryInitialized = true
            }

            val module = JavaAudioDeviceModule.builder(appContext)
                // AEC/NS software WebRTC: konsisten di semua ponsel (AEC hardware sering buruk)
                .setUseHardwareAcousticEchoCanceler(false)
                .setUseHardwareNoiseSuppressor(false)
                // Volume media + speaker, sama seperti AudioEngine (suara bisa sangat keras)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                    override fun onWebRtcAudioRecordInitError(errorMessage: String?) = fail("Mikrofon: $errorMessage")
                    override fun onWebRtcAudioRecordStartError(
                        errorCode: JavaAudioDeviceModule.AudioRecordStartErrorCode?, errorMessage: String?
                    ) = fail("Mikrofon: $errorMessage")
                    override fun onWebRtcAudioRecordError(errorMessage: String?) = fail("Mikrofon: $errorMessage")
                })
                .setAudioTrackErrorCallback(object : JavaAudioDeviceModule.AudioTrackErrorCallback {
                    override fun onWebRtcAudioTrackInitError(errorMessage: String?) = fail("Speaker: $errorMessage")
                    override fun onWebRtcAudioTrackStartError(
                        errorCode: JavaAudioDeviceModule.AudioTrackStartErrorCode?, errorMessage: String?
                    ) = fail("Speaker: $errorMessage")
                    override fun onWebRtcAudioTrackError(errorMessage: String?) = fail("Speaker: $errorMessage")
                })
                .createAudioDeviceModule()
            adm = module

            val f = PeerConnectionFactory.builder().setAudioDeviceModule(module).createPeerConnectionFactory()
            factory = f

            // Routing Input/Output Device (Phone/Kabel/Bluetooth) yang sama dengan Nearby & Hotspot
            AudioRouting.init(appContext)
            val r = WebRtcRouting(module)
            routing = r
            AudioRouting.setIntercomActive(true)
            AudioRouting.applyTo(r)
            AudioRouting.addListener(routeListener)

            val constraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
            }
            val source = f.createAudioSource(constraints)
            audioSource = source
            localTrack = f.createAudioTrack("mic-$selfId", source).also { it.setEnabled(!muted) }
        } catch (e: Throwable) {
            fail("Gagal memulai WebRTC: ${e.message}")
            doStop()
            return
        }

        TurnCredentials.refreshIfNeeded() // blocking singkat (maks. ~3 dtk) di thread WebRTC; gagal = STUN saja
        signalingDownSince = SystemClock.elapsedRealtime()
        Log.i(TAG, "[$room] CONNECTING: memulai interkom internet, self=$selfId sesi=$session stun=${WebRtcConfig.STUN_URLS}")
        updateStatus() // CONNECTING
        signaling.announce(selfName, session) // dicatat dulu; ditulis begitu tersambung
        signaling.start()

        exec.scheduleWithFixedDelay(
            { guarded { heartbeat() } }, WebRtcConfig.HEARTBEAT_MS, WebRtcConfig.HEARTBEAT_MS, TimeUnit.MILLISECONDS
        )
        exec.scheduleWithFixedDelay(
            { guarded { maintenance() } }, WebRtcConfig.MAINTENANCE_MS, WebRtcConfig.MAINTENANCE_MS, TimeUnit.MILLISECONDS
        )
        exec.scheduleWithFixedDelay(
            { guarded { pollStats() } }, WebRtcConfig.STATS_MS, WebRtcConfig.STATS_MS, TimeUnit.MILLISECONDS
        )
        // AudioTrack WebRTC dibuat ulang tiap playout mulai lagi: terapkan ulang output pilihan pengguna
        exec.scheduleWithFixedDelay({ guarded { routing?.reapplyIfTrackChanged() } }, 1, 1, TimeUnit.SECONDS)
    }

    private fun doStop() {
        if (stopped) return
        stopped = true
        Log.i(TAG, "[$room] DISCONNECTED: interkom internet dihentikan")
        signaling.stop() // hapus kehadiran kita -> rider lain menutup koneksi ke kita
        links.keys.toList().forEach { closeLink(it, notify = false) }
        links.clear()
        presence.clear()
        AudioRouting.removeListener(routeListener)
        AudioRouting.setIntercomActive(false) // tutup link Bluetooth SCO bila dibuka
        routing = null
        try { localTrack?.dispose() } catch (_: Throwable) { }
        try { audioSource?.dispose() } catch (_: Throwable) { }
        try { factory?.dispose() } catch (_: Throwable) { }
        try { adm?.release() } catch (_: Throwable) { }
        localTrack = null; audioSource = null; factory = null; adm = null
        lastPeers = emptyList()
        listener.onPeersChanged(emptyList())
        listener.onActivity(false, false)
        exec.shutdown()
    }

    private fun fail(message: String) {
        if (errorReported) return
        errorReported = true
        Log.e(TAG, "[$room] FAILED: $message")
        listener.onError(message)
    }

    // ---------------------------------------------------------------- jam server & kehadiran

    private fun heartbeat() {
        signaling.announce(selfName, session)
    }

    private fun onClockReady(offset: Long) {
        clockOffset = offset
        if (clockReady) return
        clockReady = true
        Log.i(TAG, "[$room] jam server siap, selisih=${offset}ms")
        val pendingMessages = ArrayList(deferred)
        deferred.clear()
        pendingMessages.forEach { (key, msg) -> handleMessage(key, msg) }
        reconcile()
    }

    private fun serverNow() = System.currentTimeMillis() + clockOffset

    private fun isFresh(p: PeerInfo) = serverNow() - p.ts <= WebRtcConfig.PRESENCE_TTL_MS

    // ---------------------------------------------------------------- FirebaseSignaling.Listener

    override fun onStateChanged(state: FirebaseSignaling.State, detail: String) {
        Log.i(TAG, "[$room] signaling $state: $detail")
    }

    override fun onFatal(message: String) = post { fail(message); doStop() }

    override fun onServerOffset(offsetMs: Long) = post { onClockReady(offsetMs) }

    override fun onConnectionChanged(connected: Boolean) = post {
        if (connected) {
            if (!signalingUp) signalingUpSince = SystemClock.elapsedRealtime()
            signalingUp = true
        } else if (signalingUp) {
            signalingUp = false
            signalingDownSince = SystemClock.elapsedRealtime()
        }
        listener.onSignalingChanged(connected)
        updateStatus()
    }

    override fun onPeerChanged(id: String, node: JSONObject?) = post {
        if (node == null) presence.remove(id) else putPresence(id, node)
        reconcile()
    }

    override fun onMessage(key: String, msg: JSONObject) = post { handleMessage(key, msg) }

    private fun putPresence(id: String, node: JSONObject) {
        if (id == selfId) return
        presence[id] = PeerInfo(
            id = id,
            name = node.optString("n", "Rider").ifBlank { "Rider" },
            session = node.optString("s", ""),
            ts = node.optLong("t", 0L)
        )
    }

    // ---------------------------------------------------------------- rekonsiliasi koneksi

    /** Samakan daftar koneksi dengan daftar rider yang hadir. Hanya sisi ber-id lebih besar yang memulai. */
    private fun reconcile() {
        if (!clockReady || stopped) return
        val fresh = presence.values.filter(::isFresh).associateBy { it.id }

        links.keys.toList().filter { it !in fresh }.forEach { closeLink(it) }

        for (p in fresh.values) {
            val link = links[p.id]
            if (selfId > p.id) {
                if (link == null || link.remoteSession != p.session) connect(p)
            } else if (link != null && link.remoteSession != p.session) {
                closeLink(p.id) // rider itu memulai ulang sesi; tunggu offer barunya
            }
        }
    }

    private fun maintenance() {
        if (!clockReady) {
            // Jam server tak kunjung datang (mis. .info/serverTimeOffset tertahan): jangan biarkan "0 rider" macet
            if (signalingUp && SystemClock.elapsedRealtime() - signalingUpSince > CLOCK_FALLBACK_MS) {
                Log.w(TAG, "[$room] jam server belum tersedia, memakai jam ponsel (selisih 0)")
                onClockReady(0L)
            }
            return
        }
        presence.entries.removeAll { !isFresh(it.value) }
        val now = SystemClock.elapsedRealtime()
        for (link in links.values.toList()) {
            val st = link.state
            val dead = st == PeerConnection.PeerConnectionState.FAILED ||
                st == PeerConnection.PeerConnectionState.CLOSED ||
                (st == PeerConnection.PeerConnectionState.DISCONNECTED &&
                    now - link.disconnectedAt > WebRtcConfig.DISCONNECT_GRACE_MS) ||
                (st != PeerConnection.PeerConnectionState.CONNECTED &&
                    now - link.createdAt > WebRtcConfig.CONNECT_TIMEOUT_MS)
            if (dead) {
                if (!link.everConnected) linkFailures++ // gagal tersambung (NAT/jaringan), bukan rider yang pergi
                closeLink(link.peerId)
            }
        }
        adaptJitter()
        reconcile() // sisi offerer membuat ulang koneksi yang tadi ditutup
        updateStatus()
    }

    /**
     * Status sambungan untuk UI. Audio P2P yang hidup selalu dianggap TERSAMBUNG walau signaling sempat putus.
     * GAGAL = signaling tak kunjung tersambung, atau koneksi ke rider berulang kali gagal tanpa pernah berhasil.
     */
    private fun updateStatus() {
        if (stopped) return
        val now = SystemClock.elapsedRealtime()
        val audioUp = links.values.any { it.state == PeerConnection.PeerConnectionState.CONNECTED }
        val status = when {
            audioUp -> NetStatus.CONNECTED
            !signalingUp ->
                if (now - signalingDownSince > WebRtcConfig.SIGNALING_FAIL_MS) NetStatus.FAILED else NetStatus.CONNECTING
            linkFailures >= WebRtcConfig.MAX_LINK_FAILURES -> NetStatus.FAILED
            links.isNotEmpty() -> NetStatus.CONNECTING
            // Rider lain sudah terdeteksi di ruang tetapi negosiasi (offer/answer) belum dimulai
            presence.values.any(::isFresh) && clockReady -> NetStatus.CONNECTING
            else -> NetStatus.CONNECTED // sudah di ruang, menunggu rider lain
        }
        if (status != lastStatus) {
            Log.i(TAG, "[$room] status $lastStatus -> $status (links=${links.size}, hadir=${presence.size})")
            lastStatus = status
            listener.onNetStatus(status)
        }
    }

    // ---------------------------------------------------------------- mode kualitas audio

    /** Terapkan mode ke satu koneksi: bitrate kirim (RtpSender) + delay minimum buffer jitter (RtpReceiver). */
    private fun applyAudioMode(link: Link) {
        try {
            val sender = link.sender
            val params = sender?.parameters
            if (sender != null && params != null && params.encodings.isNotEmpty()) {
                params.encodings[0].maxBitrateBps = audioMode.sendBitrateBps
                sender.setParameters(params)
            }
        } catch (_: Throwable) { /* belum siap/tidak didukung: coba lagi saat state berubah */ }
        setJitterDelay(link, jitterTarget)
    }

    /**
     * Delay minimum buffer jitter penerima. Dipanggil lewat refleksi karena tidak semua build WebRTC
     * membuka API ini; jika tidak ada, mode tetap bekerja lewat bitrate + FEC Opus.
     */
    private fun setJitterDelay(link: Link, seconds: Double) {
        val receiver = link.receiver ?: return
        try {
            val m = receiver.javaClass.methods.firstOrNull {
                it.name == "setJitterBufferMinimumDelay" && it.parameterTypes.size == 1
            } ?: return
            val arg: Any = if (m.parameterTypes[0] == java.lang.Double.TYPE) seconds else java.lang.Double.valueOf(seconds)
            m.invoke(receiver, arg)
        } catch (_: Throwable) { }
    }

    /** Mode STABIL: naikkan buffer (maks. 1 dtk) saat paket hilang, turunkan pelan-pelan saat sinyal membaik. */
    private fun adaptJitter() {
        val mode = audioMode
        if (mode.maxJitterDelayS <= mode.minJitterDelayS) return
        var lost = 0L
        for (l in links.values) {
            if (l.state != PeerConnection.PeerConnectionState.CONNECTED) continue
            lost += max(0L, l.lostPackets - l.lostAtLastCheck)
            l.lostAtLastCheck = l.lostPackets
        }
        val before = jitterTarget
        if (lost >= WebRtcConfig.LOSS_RAISE_PACKETS) {
            jitterTarget = min(mode.maxJitterDelayS, jitterTarget + WebRtcConfig.JITTER_STEP_S)
            cleanWindows = 0
        } else if (++cleanWindows >= 3) {
            jitterTarget = max(mode.minJitterDelayS, jitterTarget - WebRtcConfig.JITTER_STEP_S)
            cleanWindows = 0
        }
        if (jitterTarget != before) links.values.forEach { setJitterDelay(it, jitterTarget) }
    }

    // ---------------------------------------------------------------- PeerConnection

    private fun buildRtcConfig(): PeerConnection.RTCConfiguration {
        val servers = ArrayList<PeerConnection.IceServer>()
        // STUN publik: kandidat server-reflexive dikumpulkan lalu ditukar lewat Firebase
        WebRtcConfig.STUN_URLS.forEach { servers += PeerConnection.IceServer.builder(it).createIceServer() }
        WebRtcConfig.TURN_SERVERS.forEach {
            servers += PeerConnection.IceServer.builder(it.url)
                .setUsername(it.username).setPassword(it.credential).createIceServer()
        }
        servers += TurnCredentials.iceServers()
        return PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceCandidatePoolSize = 2 // kumpulkan kandidat STUN lebih awal: sambung lebih cepat
            // Terus kumpulkan kandidat baru: membantu saat ponsel pindah Wi-Fi <-> seluler
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            // Semua jenis kandidat (host, srflx lewat STUN, relay bila ada TURN) + TCP sebagai cadangan
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
            candidateNetworkPolicy = PeerConnection.CandidateNetworkPolicy.ALL
        }
    }

    private fun newLink(peerId: String, name: String, remoteSession: String): Link? {
        val f = factory ?: return null
        val track = localTrack ?: return null
        closeLink(peerId, notify = false)

        val holder = arrayOfNulls<Link>(1)
        val observer = object : PcObserverAdapter() {
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                Log.i(TAG, "[$room] ICE $peerId: $state")
            }

            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                Log.d(TAG, "[$room] ICE gathering $peerId: $state")
            }

            override fun onIceCandidate(candidate: IceCandidate?) {
                val c = candidate ?: return
                Log.d(TAG, "[$room] kandidat lokal untuk $peerId: ${Regex("typ (\\w+)").find(c.sdp)?.groupValues?.get(1) ?: "?"}")
                post {
                    val l = holder[0] ?: return@post
                    if (l.closed || links[peerId] !== l) return@post
                    sendSignal(peerId, "ice") {
                        put("d", c.sdp); put("m", c.sdpMid ?: ""); put("i", c.sdpMLineIndex)
                    }
                }
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                val s = newState ?: return
                post {
                    val l = holder[0] ?: return@post
                    if (l.closed) return@post
                    l.state = s
                    Log.i(TAG, "[$room] koneksi $peerId: $s")
                    when (s) {
                        PeerConnection.PeerConnectionState.CONNECTED -> {
                            l.disconnectedAt = 0L
                            l.everConnected = true
                            linkFailures = 0
                            applyGain(l)
                            applyAudioMode(l)
                            notifyPeers()
                        }
                        PeerConnection.PeerConnectionState.DISCONNECTED -> {
                            l.disconnectedAt = SystemClock.elapsedRealtime()
                            notifyPeers()
                        }
                        PeerConnection.PeerConnectionState.FAILED,
                        PeerConnection.PeerConnectionState.CLOSED -> notifyPeers()
                        else -> Unit
                    }
                }
            }

            override fun onDataChannel(channel: DataChannel?) {
                val ch = channel ?: return
                post {
                    val l = holder[0] ?: return@post
                    if (!l.closed && l.peerId == peerId) {
                        // Saluran "status" (baterai) dipisah dari "music"; label lain tetap diperlakukan sebagai musik seperti sebelumnya
                        if (ch.label() == "status") attachStatusChannel(l, ch) else attachMusicChannel(l, ch)
                    }
                }
            }

            override fun onTrack(transceiver: RtpTransceiver?) {
                val remote = transceiver?.receiver?.track() as? AudioTrack ?: return
                post {
                    val l = holder[0] ?: return@post
                    if (l.closed) return@post
                    l.remoteTrack = remote
                    l.receiver = transceiver?.receiver
                    remote.setEnabled(true)
                    applyGain(l)
                    setJitterDelay(l, jitterTarget)
                }
            }
        }

        val pc = f.createPeerConnection(buildRtcConfig(), observer) ?: return null
        val link = Link(peerId, name, remoteSession, pc)
        holder[0] = link
        link.sender = pc.addTrack(track, listOf("intercom"))
        links[peerId] = link
        return link
    }

    private fun closeLink(peerId: String, notify: Boolean = true) {
        val link = links.remove(peerId) ?: return
        link.closed = true
        musicChannels.remove(peerId)?.let { ch ->
            try { ch.unregisterObserver() } catch (_: Throwable) { }
            try { ch.close() } catch (_: Throwable) { }
            try { ch.dispose() } catch (_: Throwable) { }
        }
        statusChannels.remove(peerId)?.let { ch ->
            try { ch.unregisterObserver() } catch (_: Throwable) { }
            try { ch.close() } catch (_: Throwable) { }
            try { ch.dispose() } catch (_: Throwable) { }
        }
        try { link.pc.close() } catch (_: Throwable) { }
        try { link.pc.dispose() } catch (_: Throwable) { }
        if (notify) notifyPeers()
    }

    /** Sisi offerer: buat koneksi + offer lalu kirim lewat Firebase. */
    private fun connect(p: PeerInfo) {
        val link = newLink(p.id, p.name, p.session) ?: return
        // Saluran data untuk "Dengar bareng": dibuat oleh sisi offerer, sisi lain menerimanya lewat onDataChannel
        try {
            link.pc.createDataChannel("music", DataChannel.Init().apply { ordered = true })
                ?.let { attachMusicChannel(link, it) }
        } catch (_: Throwable) { }
        try {
            link.pc.createDataChannel("status", DataChannel.Init().apply { ordered = true })
                ?.let { attachStatusChannel(link, it) }
        } catch (_: Throwable) { }
        link.pc.createOffer(object : SdpAdapter() {
            override fun onCreateSuccess(desc: SessionDescription?) {
                val d = desc ?: return
                val tuned = SessionDescription(d.type, tuneOpus(d.description))
                post {
                    if (link.closed) return@post
                    link.pc.setLocalDescription(object : SdpAdapter() {
                        override fun onSetSuccess() = post {
                            if (!link.closed) sendSignal(p.id, "offer") { put("d", tuned.description) }
                        }
                        override fun onSetFailure(error: String?) = post { closeLink(p.id) }
                    }, tuned)
                }
            }
            override fun onCreateFailure(error: String?) = post { closeLink(p.id) }
        }, MediaConstraints())
    }

    // ---------------------------------------------------------------- pesan signaling masuk

    private fun handleMessage(key: String, msg: JSONObject) {
        if (!clockReady) { deferred += key to msg; return }
        if (!seenKeys.add(key)) return
        if (seenKeys.size > 300) seenKeys.remove(seenKeys.first())
        signaling.deleteMessage(key) // sekali baca; menjaga database tetap kecil

        val ts = msg.optLong("ts", 0L)
        if (ts > 0 && serverNow() - ts > WebRtcConfig.MESSAGE_TTL_MS) return // sisa sesi lama

        val from = msg.optString("f")
        val remoteSession = msg.optString("ss")
        if (from.isEmpty() || from == selfId || stopped) return
        presence[from]?.let { if (it.session.isNotEmpty() && it.session != remoteSession) return }

        when (msg.optString("ty")) {
            "offer" -> handleOffer(from, remoteSession, msg.optString("d"))
            "answer" -> handleAnswer(from, remoteSession, msg.optString("d"))
            "ice" -> handleIce(from, remoteSession, msg)
        }
    }

    /** Sisi answerer: offer baru selalu berarti koneksi baru. */
    private fun handleOffer(from: String, remoteSession: String, sdp: String) {
        if (sdp.isEmpty()) return
        val name = presence[from]?.name ?: "Rider"
        val link = newLink(from, name, remoteSession) ?: return
        link.pc.setRemoteDescription(object : SdpAdapter() {
            override fun onSetSuccess() = post {
                if (link.closed) return@post
                link.remoteReady = true
                flushIce(link)
                link.pc.createAnswer(object : SdpAdapter() {
                    override fun onCreateSuccess(desc: SessionDescription?) {
                        val d = desc ?: return
                        val tuned = SessionDescription(d.type, tuneOpus(d.description))
                        post {
                            if (link.closed) return@post
                            link.pc.setLocalDescription(object : SdpAdapter() {
                                override fun onSetSuccess() = post {
                                    if (!link.closed) sendSignal(from, "answer") { put("d", tuned.description) }
                                }
                                override fun onSetFailure(error: String?) = post { closeLink(from) }
                            }, tuned)
                        }
                    }
                    override fun onCreateFailure(error: String?) = post { closeLink(from) }
                }, MediaConstraints())
            }
            override fun onSetFailure(error: String?) = post { closeLink(from) }
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    private fun handleAnswer(from: String, remoteSession: String, sdp: String) {
        val link = links[from] ?: return
        if (link.remoteSession != remoteSession || sdp.isEmpty()) return
        if (link.pc.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER) return
        link.pc.setRemoteDescription(object : SdpAdapter() {
            override fun onSetSuccess() = post {
                if (link.closed) return@post
                link.remoteReady = true
                flushIce(link)
            }
            override fun onSetFailure(error: String?) = post { closeLink(from) }
        }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    private fun handleIce(from: String, remoteSession: String, msg: JSONObject) {
        val link = links[from] ?: return
        if (link.remoteSession != remoteSession) return
        val candidate = IceCandidate(msg.optString("m"), msg.optInt("i"), msg.optString("d"))
        if (link.remoteReady) link.pc.addIceCandidate(candidate) else link.pendingIce += candidate
    }

    private fun flushIce(link: Link) {
        link.pendingIce.forEach { link.pc.addIceCandidate(it) }
        link.pendingIce.clear()
    }

    private fun sendSignal(to: String, type: String, fill: JSONObject.() -> Unit) {
        val msg = JSONObject().put("f", selfId).put("ss", session).put("ty", type).put("ts", serverNow())
        msg.fill()
        signaling.send(to, msg)
    }

    // ---------------------------------------------------------------- volume, status, aktivitas suara

    private fun applyGain(link: Link) {
        // 300% = +24 dB seperti AudioEngine, tetapi WebRTC membatasi volume track maksimal 10x (+20 dB)
        val gain = 10.0.pow(BoostScale.toDb(boostPercent) / 20.0).coerceAtMost(10.0)
        try { link.remoteTrack?.setVolume(gain) } catch (_: Throwable) { }
    }

    private fun notifyPeers() {
        val now = links.values
            .filter { it.state == PeerConnection.PeerConnectionState.CONNECTED }
            .map { Peer("net:${it.peerId}", it.name, it.peerId) }
            .sortedBy { it.id }
        if (now != lastPeers) {
            lastPeers = now
            listener.onPeersChanged(now)
        }
        updateStatus()
    }

    /** Baca tingkat energi audio dari getStats() untuk indikator "berbicara" dan auto-ducking musik. */
    /** RTT (detik, dari candidate-pair) dan loss per interval -> kualitas jalur ke rider ini; dipublikasikan untuk semua rider. */
    private fun updateQuality(link: Link, rttSec: Double, lost: Long, recv: Long) {
        if (rttSec >= 0) {
            val raw = (rttSec * 1000).toLong()
            link.rttMs = if (link.rttMs < 0) raw else (link.rttMs * 7 + raw * 3) / 10
        }
        if (lost >= 0 && recv >= 0) {
            val dl = (lost - link.qLost).coerceAtLeast(0)
            val dr = (recv - link.qRecv).coerceAtLeast(0)
            if (dl + dr > 0) link.lossPct = 100f * dl / (dl + dr)
            link.qLost = lost; link.qRecv = recv
        }
        val map = HashMap<String, PeerQuality>()
        for (l in links.values) {
            if (l.state == PeerConnection.PeerConnectionState.CONNECTED) {
                map["net:${l.peerId}"] = PeerQuality.from(if (l.rttMs >= 0) l.rttMs else null, l.lossPct)
            }
        }
        listener.onPeerQuality(map)
    }

    private fun pollStats() {
        val connected = links.values.filter { it.state == PeerConnection.PeerConnectionState.CONNECTED }
        if (connected.isEmpty()) {
            publishActivity()
            return
        }
        for (link in connected) {
            link.pc.getStats { report ->
                var inEnergy = -1.0
                var outEnergy = -1.0
                var lost = -1L
                var recv = -1L
                var rttNominated = -1.0
                var rttAny = -1.0
                for (s in report.statsMap.values) {
                    if (s.type == "candidate-pair" && s.members["state"] == "succeeded") {
                        (s.members["currentRoundTripTime"] as? Number)?.toDouble()?.let { r ->
                            if (s.members["nominated"] == true) rttNominated = r
                            rttAny = if (rttAny < 0) r else minOf(rttAny, r)
                        }
                    }
                    val kind = s.members["kind"] ?: s.members["mediaType"]
                    if (kind != "audio") continue
                    if (s.type == "inbound-rtp") {
                        (s.members["packetsLost"] as? Number)?.let { lost = it.toLong() }
                        (s.members["packetsReceived"] as? Number)?.let { recv = it.toLong() }
                    }
                    val energy = (s.members["totalAudioEnergy"] as? Number)?.toDouble() ?: continue
                    when (s.type) {
                        "inbound-rtp" -> inEnergy = maxOf(inEnergy, energy)
                        "media-source" -> outEnergy = maxOf(outEnergy, energy)
                    }
                }
                post {
                    if (link.closed) return@post
                    if (lost >= 0) link.lostPackets = lost
                    updateQuality(link, if (rttNominated >= 0) rttNominated else rttAny, lost, recv)
                    // Energi bersifat kumulatif: bandingkan selisihnya dengan pembacaan sebelumnya
                    if (inEnergy >= 0) {
                        link.inActive = link.lastInEnergy >= 0 && inEnergy - link.lastInEnergy > ENERGY_DELTA
                        link.lastInEnergy = inEnergy
                    }
                    if (outEnergy >= 0) {
                        link.outActive = link.lastOutEnergy >= 0 && outEnergy - link.lastOutEnergy > ENERGY_DELTA
                        link.lastOutEnergy = outEnergy
                    }
                    publishActivity()
                }
            }
        }
    }

    private fun publishActivity() {
        val now = SystemClock.elapsedRealtime()
        if (links.values.any { it.inActive }) incomingUntil = now + 600
        if (!muted && links.values.any { it.outActive }) transmitUntil = now + 300
        val incoming = now < incomingUntil
        val transmitting = !muted && now < transmitUntil
        if (incoming != lastIn || transmitting != lastTx) {
            lastIn = incoming
            lastTx = transmitting
            listener.onActivity(transmitting, incoming)
        }
    }

    // ---------------------------------------------------------------- util

    private fun post(block: () -> Unit) {
        try {
            exec.execute { guarded(block) }
        } catch (_: RejectedExecutionException) { /* sudah dimatikan */ }
    }

    private fun guarded(block: () -> Unit) {
        try { block() } catch (e: Throwable) { /* jangan sampai satu galat mematikan thread kerja */ }
    }

    /**
     * Opus: FEC aktif, DTX mati (tidak ada lagi mode hemat data), mono, fullband 48 kHz, batas bitrate
     * [WebRtcConfig.OPUS_CEILING_BPS]. Bitrate sebenarnya diatur per mode lewat RtpSender ([applyAudioMode]).
     */
    private fun tuneOpus(sdp: String): String {
        val pt = Regex("a=rtpmap:(\\d+) opus/48000/2").find(sdp)?.groupValues?.get(1) ?: return sdp
        val params = "minptime=10;useinbandfec=1;usedtx=0;stereo=0;sprop-stereo=0;" +
            "maxaveragebitrate=${WebRtcConfig.OPUS_CEILING_BPS};maxplaybackrate=48000"
        val fmtp = Regex("a=fmtp:$pt .*")
        return if (fmtp.containsMatchIn(sdp)) {
            fmtp.replace(sdp) { "a=fmtp:$pt $params" }
        } else {
            Regex("(a=rtpmap:$pt opus/48000/2\r?\n)").replace(sdp) { it.value + "a=fmtp:$pt $params\r\n" }
        }
    }

    private open class SdpAdapter : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }

    private open class PcObserverAdapter : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidate(candidate: IceCandidate?) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(channel: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}
        override fun onTrack(transceiver: RtpTransceiver?) {}
        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {}
    }

    private companion object {
        const val STATUS_MAGIC: Byte = 0x53 // 'S': awal paket status baterai di saluran "status"
        /** Selisih totalAudioEnergy per 250 ms yang dianggap "ada suara" (≈ tingkat audio 0,02). */
        const val ENERGY_DELTA = 1e-4
        @Volatile var factoryInitialized = false
        const val TAG = "MyTuring-WebRtc"
        const val CLOCK_FALLBACK_MS = 5_000L
    }
}
