package com.turing.rider.hotspot

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.turing.rider.radar.RadarFix
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer

enum class HotspotRole { HOST, CLIENT }

enum class HotspotPhase { IDLE, STARTING_AP, WAITING_CLIENTS, JOINING_WIFI, CONNECTING, CONNECTED, RECONNECTING, FAILED }

/** Titik temu UI -> Service: QR yang baru dipindai menunggu diproses saat Interkom dinyalakan sebagai klien. */
object HotspotSession {
    @Volatile var pendingPairing: HsPairing? = null
}

/**
 * Fasad Interkom Hotspot (LAN Only) untuk IntercomService. Setara NearbyIntercom, tetapi memakai Wi-Fi hotspot lokal:
 *  - Host  : [HotspotHostWifi] (LocalOnlyHotspot) + [HotspotServer] (relay bintang).
 *  - Klien : [HotspotClientWifi] (WifiNetworkSpecifier) + [HotspotClient].
 * Tidak memakai internet/Firebase/STUN/TURN dan tidak memakai kuota data: soket diikat ke jaringan hotspot.
 * Audio memakai AudioEngine yang sama dengan mode P2P/Internet (PCM 16 kHz mono, frame 20 ms); Bluetooth helm/headset
 * tetap dipakai sistem untuk keluar-masuk suara seperti biasa.
 */
class HotspotIntercom(
    context: Context,
    private val cb: Callback,
    private val events: Events
) {
    interface Callback {
        /** Daftar rider LAIN di room (klien: Host + klien lain; Host: semua klien). id = riderId. */
        fun onPeersChanged(peers: List<HsPeer>)
        fun onAudioReceived(peerId: String, pcm: ByteArray)
        fun onLocationReceived(peerId: String, fix: RadarFix)
        fun onChatReceived(peerId: String, json: ByteArray)
        fun onMusicPacket(peerId: String, packet: ByteArray)
        fun onError(message: String)
        /** RTT jalur audio ke tiap rider (ms): Host = RTT Host<->klien; klien = RTT sendiri ke Host (+ RTT rider itu ke Host). */
        fun onPeerRtts(rtts: Map<String, Int>) {}
        fun onPeerStatus(peerId: String, batteryPct: Int, charging: Boolean) {}
    }

    interface Events {
        fun onPhase(phase: HotspotPhase, detail: String?)
        /** Host: data QR terbaru (null = tidak ada). */
        fun onPairing(pairing: HsPairing?)
    }

    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val hostWifi = HotspotHostWifi(appContext)
    private val clientWifi = HotspotClientWifi(appContext)

    @Volatile private var server: HotspotServer? = null
    @Volatile private var client: HotspotClient? = null
    @Volatile private var active = false
    private var pairing: HsPairing? = null
    private var netInfo: HotspotNetInfo? = null
    private var room = ""
    private var port = 0
    private var selfId = ""
    private var selfName = ""
    private var hostName = ""
    @Volatile private var peers: List<HsPeer> = emptyList()

    val isActive: Boolean get() = active

    // ---------------------------------------------------------------- Host

    /** Buat room + nyalakan hotspot. [roomId] = Room ID baru untuk sesi ini. */
    fun startHost(roomId: String, riderId: String, riderName: String) {
        if (active) return
        active = true
        room = roomId; selfId = riderId; selfName = riderName; hostName = riderName
        events.onPhase(HotspotPhase.STARTING_AP, null)
        hostWifi.start(object : HotspotHostWifi.Callback {
            override fun onReady(info: HotspotNetInfo) {
                if (!active) return
                netInfo = info
                try {
                    val s = HotspotServer(room, selfId, selfName, serverListener)
                    port = s.start()
                    server = s
                } catch (e: IOException) {
                    fail("Gagal membuka server interkom: ${e.message}"); return
                }
                publishPairing()
                events.onPhase(HotspotPhase.WAITING_CLIENTS, null)
                if (info.hostIp == null) pollHostIp(0)
                scheduleTokenRefresh()
            }

            override fun onFailed(message: String) = fail(message)

            override fun onStopped() {
                if (active) fail("Hotspot dimatikan oleh sistem. Nyalakan ulang Interkom Hotspot.")
            }
        })
    }

    /** Buat token baru dan QR baru (QR lama berhenti berlaku untuk pairing baru; rider yang sudah masuk tetap tersambung). */
    fun refreshQr() {
        val s = server ?: return
        s.refreshToken()
        publishPairing()
        scheduleTokenRefresh()
    }

    private fun publishPairing() {
        val s = server ?: return
        val n = netInfo ?: return
        val p = HsPairing(
            ssid = n.ssid, password = n.password, security = n.security, room = room,
            host = n.hostIp.orEmpty(), port = port, token = s.currentToken(),
            expiresAtMs = s.tokenExpiry(), hostName = hostName
        )
        pairing = p
        events.onPairing(p)
    }

    private fun pollHostIp(attempt: Int) {
        if (!active || attempt > 10) return
        handler.postDelayed({
            if (!active) return@postDelayed
            val ip = HotspotHostWifi.detectHostIp()
            if (ip != null) { netInfo = netInfo?.copy(hostIp = ip); publishPairing() } else pollHostIp(attempt + 1)
        }, 700)
    }

    private fun scheduleTokenRefresh() {
        handler.removeCallbacks(tokenRefresh)
        handler.postDelayed(tokenRefresh, (HotspotServer.DEFAULT_TOKEN_TTL_MS * 8 / 10))
    }

    private val tokenRefresh = Runnable { if (active && server != null) refreshQr() }

    private val serverListener = object : HotspotServer.Listener {
        override fun onClientsChanged(clients: List<HsPeer>) {
            peers = clients
            cb.onPeersChanged(clients)
            if (active && server != null) {
                events.onPhase(if (clients.isEmpty()) HotspotPhase.WAITING_CLIENTS else HotspotPhase.CONNECTED, null)
            }
        }
        override fun onAudio(srcId: String, pcm: ByteArray) = cb.onAudioReceived(srcId, pcm)
        override fun onLocation(srcId: String, data: ByteArray) { decodeFix(data)?.let { cb.onLocationReceived(srcId, it) } }
        override fun onChat(srcId: String, data: ByteArray) = cb.onChatReceived(srcId, data)
        override fun onMusic(srcId: String, data: ByteArray) = cb.onMusicPacket(srcId, data)
        override fun onStatus(srcId: String, batteryPct: Int, charging: Boolean) = cb.onPeerStatus(srcId, batteryPct, charging)
        override fun onRtts(rtts: Map<String, Int>) = cb.onPeerRtts(rtts)
    }

    // ---------------------------------------------------------------- Klien

    /** Sambung ke Wi-Fi Host dari data QR, lalu bergabung ke room-nya. */
    fun startClient(p: HsPairing, riderId: String, riderName: String) {
        if (active) return
        active = true
        pairing = p; room = p.room; selfId = riderId; selfName = riderName
        events.onPhase(HotspotPhase.JOINING_WIFI, null)
        val c = HotspotClient(riderId, riderName, clientListener)
        client = c
        var started = false
        clientWifi.connect(p, object : HotspotClientWifi.Callback {
            override fun onReady(network: android.net.Network) {
                if (!active) return
                if (!started) {
                    started = true
                    events.onPhase(HotspotPhase.CONNECTING, null)
                    c.start(p, hostProvider = { clientWifi.gateway() ?: p.host.ifBlank { null } }, socketProvider = {
                        val n = clientWifi.network ?: throw IOException("Wi-Fi hotspot belum siap")
                        n.socketFactory.createSocket() as Socket // diikat ke Wi-Fi hotspot, bukan jaringan seluler
                    })
                }
            }

            override fun onLost() {
                if (active) events.onPhase(HotspotPhase.RECONNECTING, "Wi-Fi hotspot terputus, mencoba tersambung lagi…")
            }

            override fun onFailed(message: String) = fail(message)
        })
    }

    private val clientListener = object : HotspotClient.Listener {
        override fun onState(state: HotspotClient.State, detail: String?) {
            if (!active) return
            when (state) {
                HotspotClient.State.CONNECTED -> events.onPhase(HotspotPhase.CONNECTED, null)
                HotspotClient.State.CONNECTING -> events.onPhase(HotspotPhase.CONNECTING, null)
                HotspotClient.State.RECONNECTING -> events.onPhase(HotspotPhase.RECONNECTING, null)
                HotspotClient.State.FAILED -> fail(
                    when (detail) {
                        HsProto.FAIL_TOKEN -> "QR ditolak atau sudah kedaluwarsa. Minta Host memperbarui QR lalu scan ulang."
                        HsProto.FAIL_ROOM -> "Room ID tidak cocok dengan Host."
                        HsProto.FAIL_FULL -> "Room penuh."
                        else -> "Gagal bergabung ke room Hotspot."
                    }
                )
                HotspotClient.State.IDLE -> Unit
            }
        }
        override fun onRoster(peers: List<HsPeer>) { this@HotspotIntercom.peers = peers; cb.onPeersChanged(peers) }
        override fun onAudio(srcId: String, pcm: ByteArray) = cb.onAudioReceived(srcId, pcm)
        override fun onLocation(srcId: String, data: ByteArray) { decodeFix(data)?.let { cb.onLocationReceived(srcId, it) } }
        override fun onChat(srcId: String, data: ByteArray) = cb.onChatReceived(srcId, data)
        override fun onMusic(srcId: String, data: ByteArray) = cb.onMusicPacket(srcId, data)
        override fun onStatus(srcId: String, batteryPct: Int, charging: Boolean) = cb.onPeerStatus(srcId, batteryPct, charging)
        override fun onPeerRtts(rtts: Map<String, Int>) {
            val c = client ?: return
            val mine = c.rttMs
            if (mine < 0) return
            val out = HashMap<String, Int>()
            if (c.hostId.isNotEmpty()) out[c.hostId] = mine.toInt()
            // audio rider lain mengalir klien -> Host -> rider itu: dua lompatan
            for ((id, r) in rtts) out[id] = (mine + r).toInt()
            cb.onPeerRtts(out)
        }
    }

    // ---------------------------------------------------------------- umum

    fun stop() {
        if (!active && server == null && client == null) return
        active = false
        handler.removeCallbacksAndMessages(null)
        client?.stop(); client = null
        server?.stop(); server = null
        hostWifi.stop()
        clientWifi.disconnect()
        peers = emptyList()
        pairing = null
        events.onPairing(null)
        events.onPhase(HotspotPhase.IDLE, null)
        cb.onPeersChanged(emptyList())
    }

    private fun fail(message: String) {
        if (!active) return
        // Rapikan sumber daya tetapi biarkan Service memutuskan menutup interkom lewat onError
        events.onPhase(HotspotPhase.FAILED, message)
        cb.onError(message)
    }

    fun peerIds(): List<String> = peers.map { it.id }

    /** Kirim satu frame PCM ke semua rider. Aman dipanggil dari thread audio (tanpa blokir). */
    fun broadcast(pcm: ByteArray) {
        val s = server
        if (s != null) s.sendAudio(pcm) else client?.sendAudio(pcm)
    }

    fun broadcastLocation(fix: RadarFix) {
        val data = encodeFix(fix)
        val s = server
        if (s != null) s.sendLocation(data) else client?.sendLocation(data)
    }

    fun sendChat(riderId: String, json: ByteArray): Boolean {
        val s = server
        return if (s != null) s.sendChat(riderId, json) else client?.sendChat(riderId, json) ?: false
    }

    /** Kirim status baterai kita ke semua rider (aman dipanggil saat belum tersambung: diabaikan). */
    fun broadcastStatus(batteryPct: Int, charging: Boolean) {
        val s = server
        if (s != null) s.sendStatus(batteryPct, charging) else client?.sendStatus(batteryPct, charging)
    }

    fun sendMusic(peerId: String, packet: ByteArray): Boolean {
        val s = server
        return if (s != null) s.sendMusic(peerId, packet) else client?.sendMusic(peerId, packet) ?: false
    }

    fun musicBacklog(peerId: String): Long {
        val s = server
        return if (s != null) s.musicBacklog(peerId) else client?.musicBacklog() ?: 0L
    }

    // ---------------------------------------------------------------- kodek lokasi (sama dengan tata letak Nearby, tanpa byte jenis)

    private fun encodeFix(fix: RadarFix): ByteArray {
        val name = fix.name.toByteArray(Charsets.UTF_8).let { if (it.size > MAX_NAME_BYTES) it.copyOf(MAX_NAME_BYTES) else it }
        val bb = ByteBuffer.allocate(FIX_FIXED + name.size)
        bb.put(if (fix.sos) 1 else 0).putDouble(fix.lat).putDouble(fix.lon).putFloat(fix.bearing)
            .putFloat(fix.speedMs).putInt(fix.color).put(name.size.toByte()).put(name)
        return bb.array()
    }

    private fun decodeFix(b: ByteArray): RadarFix? {
        if (b.size < FIX_FIXED) return null
        return try {
            val bb = ByteBuffer.wrap(b)
            val sos = bb.get().toInt() != 0
            val lat = bb.double; val lon = bb.double
            val bearing = bb.float; val speed = bb.float; val color = bb.int
            val n = bb.get().toInt() and 0xFF
            val name = if (b.size >= FIX_FIXED + n) String(b, FIX_FIXED, n, Charsets.UTF_8) else ""
            RadarFix(lat, lon, bearing, speed, System.currentTimeMillis(), name, color, sos)
        } catch (_: RuntimeException) { null }
    }

    private companion object {
        const val FIX_FIXED = 1 + 8 + 8 + 4 + 4 + 4 + 1
        const val MAX_NAME_BYTES = 48
    }
}
