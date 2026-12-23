package com.turing.rider.p2p

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import com.turing.rider.radar.RadarFix
import com.turing.rider.radar.RiderProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Rider lain yang sedang terhubung lewat P2P. */
data class Peer(val id: String, val name: String, val riderId: String = "")

/**
 * Interkom P2P offline lewat Google Nearby Connections (Strategy.P2P_CLUSTER = mesh banyak rider, lihat [STRATEGY]).
 *
 * - Setiap perangkat sekaligus beriklan (advertise) dan mencari (discover): koneksi terbentuk otomatis.
 * - Menghindari tabrakan permintaan koneksi: hanya sisi dengan ID lebih besar yang memanggil requestConnection.
 *   Jika sisi lawan tidak kunjung menghubungi (mis. ia belum menemukan kita), setelah jeda acak
 *   [FALLBACK_CONNECT_MIN_MS]..+[FALLBACK_CONNECT_JITTER_MS] sisi ber-ID kecil ikut memanggil, supaya rider ke-3, ke-4, dst.
 *   tidak menunggu lama.
 * - Mesh penuh: tiap pasang rider membentuk koneksi sendiri (maksimal [MAX_PEERS] lawan bicara per perangkat).
 * - Koneksi masuk diterima otomatis (rombongan sendiri, tanpa dialog konfirmasi saat berkendara).
 * - Audio dikirim sebagai Payload BYTES (satu frame 20 ms per payload) ke semua rider terhubung.
 * - Posisi GPS (Radar Rombongan) dikirim lewat koneksi yang sama sebagai Payload BYTES kecil (±30 byte + nama).
 *   Byte pertama setiap payload = jenis: [TYPE_AUDIO] atau [TYPE_LOCATION].
 *
 * Callback Nearby (koneksi, peers) tiba di main thread, tetapi payload masuk langsung dipindah ke antrean
 * Dispatchers.IO: [Callback.onAudioReceived], [Callback.onLocationReceived], dan [Callback.onChatReceived]
 * dipanggil dari thread IO (urutan per jenis terjaga), jadi main thread tidak lagi memproses audio/parsing.
 * Antrean audio dibatasi ([AUDIO_BACKLOG_FRAMES]) dan membuang frame TERTUA saat penuh, sehingga delay tidak
 * menumpuk. [broadcast] aman dipanggil dari thread audio.
 */
class NearbyIntercom(
    context: Context,
    private val callback: Callback
) {
    interface Callback {
        fun onPeersChanged(peers: List<Peer>)
        fun onAudioReceived(peerId: String, pcm: ByteArray)
        fun onLocationReceived(peerId: String, fix: RadarFix)
        fun onError(message: String)
        fun onChatReceived(peerId: String, json: ByteArray) {}
        /** Paket "Dengar bareng" (perintah + potongan file lagu). Dipanggil dari thread IO. */
        fun onMusicPacket(peerId: String, packet: ByteArray) {}
        /** RTT (ms, sudah dihaluskan) ke rider langsung, diukur tiap ±3 dtk lewat ping aplikasi. */
        fun onPeerRtt(peerId: String, rttMs: Long) {}
        /** Status baterai rider lain. */
        fun onPeerStatus(peerId: String, batteryPct: Int, charging: Boolean) {}
    }

    private class Inbound(val endpointId: String, val bytes: ByteArray)

    private val client: ConnectionsClient = Nearby.getConnectionsClient(context.applicationContext)
    private val handler = Handler(Looper.getMainLooper())

    // Pemrosesan payload masuk di luar main thread
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioIn = Channel<Inbound>(AUDIO_BACKLOG_FRAMES, BufferOverflow.DROP_OLDEST)
    private val controlIn = Channel<Inbound>(CONTROL_BACKLOG, BufferOverflow.DROP_OLDEST)
    private var audioJob: Job? = null
    private var controlJob: Job? = null

    // Payload audio keluar yang belum selesai (payloadId -> waktu kirim), untuk mencegah antrean kirim menumpuk
    private val inflight = ConcurrentHashMap<Long, Long>()
    @Volatile private var transferUpdatesSeen = false

    // Paket musik keluar yang belum selesai (payloadId -> endpoint, ukuran, waktu kirim), untuk pengaturan laju kirim file
    private class MusicOut(val endpointId: String, val size: Int, val at: Long)
    private val musicInflight = ConcurrentHashMap<Long, MusicOut>()
    @Volatile private var musicUpdatesSeen = false

    // riderId permanen + callsign, agar rider dikenali lintas sesi (Teman & Chat)
    private val localId = RiderProfile.riderId.ifBlank { UUID.randomUUID().toString().take(10) }
    private val localName get() = "$localId|${RiderProfile.name.value}"

    private val discovered = HashMap<String, String>()   // endpointId -> endpointName
    private val pending = HashSet<String>()              // sedang proses menyambung
    private val fallbackDue = HashSet<String>()          // endpoint yang giliran lawannya sudah lewat: kita boleh memulai
    private val connected = LinkedHashMap<String, Peer>()

    @Volatile private var connectedIds: List<String> = emptyList()
    @Volatile private var peerSnapshot: List<Peer> = emptyList()
    @Volatile private var active = false
    private var advRetry = 0
    private var discRetry = 0

    // ---------------------------------------------------------------- kontrol

    fun start() {
        if (active) return
        active = true
        advRetry = 0
        discRetry = 0
        startInboundWorkers()
        startAdvertising()
        startDiscovery()
        handler.postDelayed(pingRunnable, PING_MS)
    }

    // ---- kualitas koneksi: ping/pong aplikasi (tipe paket baru; versi lama mengabaikan tipe yang tidak dikenal) ----
    private val rttEma = ConcurrentHashMap<String, Long>()

    private val pingRunnable = object : Runnable {
        override fun run() {
            if (!active) return
            val ids = connectedIds
            if (ids.isNotEmpty()) {
                val buf = ByteBuffer.allocate(9).put(TYPE_PING).putLong(System.nanoTime()).array()
                for (id in ids) client.sendPayload(id, Payload.fromBytes(buf))
            }
            handler.postDelayed(this, PING_MS)
        }
    }

    /** Kirim status baterai kita ke semua rider terhubung. */
    fun broadcastStatus(batteryPct: Int, charging: Boolean) {
        val ids = connectedIds
        if (ids.isEmpty()) return
        val buf = byteArrayOf(TYPE_STATUS, batteryPct.coerceIn(0, 100).toByte(), if (charging) 1 else 0)
        for (id in ids) client.sendPayload(id, Payload.fromBytes(buf))
    }

    /** Hentikan iklan, pencarian, dan putuskan semua koneksi P2P. */
    fun stop() {
        if (!active && connected.isEmpty()) return
        active = false
        handler.removeCallbacksAndMessages(null)
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        stopInboundWorkers()
        flushStaleStreams()
        discovered.clear()
        pending.clear()
        fallbackDue.clear()
        connected.clear()
        rttEma.clear()
        connectedIds = emptyList()
        peerSnapshot = emptyList()
        callback.onPeersChanged(emptyList())
    }

    /** Id endpoint yang sedang terhubung. */
    fun peerIds(): List<String> = connectedIds

    /**
     * Kirim satu paket "Dengar bareng" ke satu rider (maks ±32 KB). Byte pertama di kabel = [TYPE_MUSIC].
     * @return false jika rider tidak terhubung.
     */
    fun sendMusic(endpointId: String, packet: ByteArray): Boolean {
        if (endpointId !in connectedIds) return false
        val buf = ByteArray(packet.size + 1)
        buf[0] = TYPE_MUSIC
        System.arraycopy(packet, 0, buf, 1, packet.size)
        val payload = Payload.fromBytes(buf)
        musicInflight[payload.id] = MusicOut(endpointId, buf.size, SystemClock.elapsedRealtime())
        client.sendPayload(endpointId, payload)
        return true
    }

    /**
     * Jumlah byte musik yang belum selesai terkirim ke [endpointId]. Bernilai 0 sampai ada konfirmasi transfer
     * pertama (perangkat yang tidak melaporkan status tidak pernah diblokir); entri yang macet >2 dtk dibuang.
     */
    fun musicBacklog(endpointId: String): Long {
        if (!musicUpdatesSeen) return 0L
        val now = SystemClock.elapsedRealtime()
        var total = 0L
        val it = musicInflight.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (now - e.value.at > MUSIC_STALE_MS) {
                it.remove()
            } else if (e.value.endpointId == endpointId) {
                total += e.value.size
            }
        }
        return total
    }

    /** Kirim satu frame PCM ke semua rider terhubung. Dipanggil dari thread audio. */
    fun broadcast(pcm: ByteArray) {
        val ids = connectedIds
        if (ids.isEmpty()) return
        if (sendBackedUp()) return // jaringan tertinggal: buang frame baru, jangan menambah delay
        val buf = ByteArray(pcm.size + 1)
        buf[0] = TYPE_AUDIO
        System.arraycopy(pcm, 0, buf, 1, pcm.size)
        val payload = Payload.fromBytes(buf)
        inflight[payload.id] = SystemClock.elapsedRealtime()
        client.sendPayload(ids, payload)
    }

    /**
     * true jika terlalu banyak frame audio keluar yang belum selesai terkirim. Payload yang macet lebih dari
     * [INFLIGHT_CANCEL_MS] dibatalkan dan dibuang. Penjaga ini baru aktif setelah ada konfirmasi transfer pertama,
     * jadi tidak pernah memblokir audio jika perangkat tidak melaporkan status transfer.
     */
    private fun sendBackedUp(): Boolean {
        val now = SystemClock.elapsedRealtime()
        val it = inflight.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (now - e.value > INFLIGHT_CANCEL_MS) {
                it.remove()
                client.cancelPayload(e.key)
            }
        }
        return transferUpdatesSeen && inflight.size > MAX_INFLIGHT_AUDIO
    }

    // ---------------------------------------------------------------- pemrosesan payload masuk (IO)

    private fun startInboundWorkers() {
        if (audioJob?.isActive != true) {
            audioJob = ioScope.launch {
                for (m in audioIn) {
                    // Frame dari endpoint yang sudah putus = sisa lama, buang
                    if (m.endpointId !in connectedIds) continue
                    try {
                        callback.onAudioReceived(m.endpointId, m.bytes.copyOfRange(1, m.bytes.size))
                    } catch (_: Exception) { /* satu frame rusak tidak boleh mematikan pekerja */ }
                }
            }
        }
        if (controlJob?.isActive != true) {
            controlJob = ioScope.launch {
                for (m in controlIn) {
                    try {
                        handleControl(m.endpointId, m.bytes)
                    } catch (_: Exception) { /* paket rusak: abaikan */ }
                }
            }
        }
    }

    private fun stopInboundWorkers() {
        audioJob?.cancel()
        controlJob?.cancel()
        audioJob = null
        controlJob = null
    }

    /** Kosongkan antrean masuk dan daftar kirim: tidak ada sisa audio/aliran lama yang terbawa ke sesi berikutnya. */
    private fun flushStaleStreams() {
        while (audioIn.tryReceive().isSuccess) { /* buang */ }
        while (controlIn.tryReceive().isSuccess) { /* buang */ }
        inflight.keys.forEach { client.cancelPayload(it) }
        inflight.clear()
        transferUpdatesSeen = false
    }

    private fun handleControl(endpointId: String, bytes: ByteArray) {
        when (bytes[0]) {
            TYPE_CHAT -> callback.onChatReceived(endpointId, bytes.copyOfRange(1, bytes.size))
            TYPE_PING -> if (bytes.size >= 9) {
                bytes[0] = TYPE_PONG // gema: waktu kirim milik si pengirim dikembalikan apa adanya
                client.sendPayload(endpointId, Payload.fromBytes(bytes))
            }
            TYPE_PONG -> if (bytes.size >= 9) {
                val raw = (System.nanoTime() - ByteBuffer.wrap(bytes, 1, 8).long) / 1_000_000
                val prev = rttEma[endpointId]
                val sm = if (prev == null) raw else (prev * 7 + raw * 3) / 10
                rttEma[endpointId] = sm
                callback.onPeerRtt(endpointId, sm)
            }
            TYPE_STATUS -> if (bytes.size >= 3) {
                callback.onPeerStatus(endpointId, (bytes[1].toInt() and 0xFF).coerceIn(0, 100), bytes[2].toInt() != 0)
            }
            TYPE_MUSIC -> if (bytes.size > 1) callback.onMusicPacket(endpointId, bytes.copyOfRange(1, bytes.size))
            TYPE_LOCATION, TYPE_LOCATION_SOS -> if (bytes.size >= LOCATION_FIXED_SIZE) {
                val bb = ByteBuffer.wrap(bytes, 1, bytes.size - 1)
                val lat = bb.double
                val lon = bb.double
                val bearing = bb.float
                val speed = bb.float
                val color = bb.int
                val nameLen = bb.get().toInt() and 0xFF
                val name = if (bytes.size >= LOCATION_FIXED_SIZE + nameLen) {
                    String(bytes, LOCATION_FIXED_SIZE, nameLen, Charsets.UTF_8)
                } else ""
                callback.onLocationReceived(
                    endpointId,
                    RadarFix(lat, lon, bearing, speed, System.currentTimeMillis(), name, color,
                        sos = bytes[0] == TYPE_LOCATION_SOS)
                )
            }
        }
    }

    /** Kirim chat ke rider yang terhubung langsung. @return false jika rider tidak terhubung via Nearby. */
    fun sendChat(riderId: String, json: ByteArray): Boolean {
        val ep = peerSnapshot.firstOrNull { it.riderId == riderId } ?: return false
        val buf = ByteArray(json.size + 1)
        buf[0] = TYPE_CHAT
        System.arraycopy(json, 0, buf, 1, json.size)
        client.sendPayload(ep.id, Payload.fromBytes(buf))
        return true
    }

    /**
     * Kirim posisi GPS + nama + warna ke semua rider terhubung (Radar Rombongan, Mode Offline).
     * Format: [jenis][lat:8][lon:8][arah:4][kecepatan:4][warna:4][panjang nama:1][nama UTF-8]
     */
    fun broadcastLocation(fix: RadarFix) {
        val ids = connectedIds
        if (ids.isEmpty()) return
        val name = fix.name.toByteArray(Charsets.UTF_8).let { if (it.size > MAX_NAME_BYTES) it.copyOf(MAX_NAME_BYTES) else it }
        val bb = ByteBuffer.allocate(LOCATION_FIXED_SIZE + name.size)
        bb.put(if (fix.sos) TYPE_LOCATION_SOS else TYPE_LOCATION)
            .putDouble(fix.lat)
            .putDouble(fix.lon)
            .putFloat(fix.bearing)
            .putFloat(fix.speedMs)
            .putInt(fix.color)
            .put(name.size.toByte())
            .put(name)
        client.sendPayload(ids, Payload.fromBytes(bb.array()))
    }

    // ---------------------------------------------------------------- advertise & discover

    private fun startAdvertising() {
        val options = AdvertisingOptions.Builder().setStrategy(STRATEGY).build()
        client.startAdvertising(localName, SERVICE_ID, lifecycleCallback, options)
            .addOnFailureListener { e ->
                if (statusOf(e) == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING) return@addOnFailureListener
                if (!active) return@addOnFailureListener
                callback.onError(describe(e))
                if (++advRetry <= MAX_RETRY) handler.postDelayed({ if (active) startAdvertising() }, RETRY_MS)
            }
    }

    private fun startDiscovery() {
        val options = DiscoveryOptions.Builder().setStrategy(STRATEGY).build()
        client.startDiscovery(SERVICE_ID, discoveryCallback, options)
            .addOnFailureListener { e ->
                if (statusOf(e) == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING) return@addOnFailureListener
                if (!active) return@addOnFailureListener
                callback.onError(describe(e))
                if (++discRetry <= MAX_RETRY) handler.postDelayed({ if (active) startDiscovery() }, RETRY_MS)
            }
    }

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (!active) return
            discovered[endpointId] = info.endpointName
            maybeConnect(endpointId)
        }

        override fun onEndpointLost(endpointId: String) {
            discovered.remove(endpointId)
        }
    }

    /** Hanya sisi ber-ID lebih besar yang memulai koneksi; sisi lain menunggu dan menerima. */
    private fun maybeConnect(endpointId: String) {
        if (!active || endpointId in connected || endpointId in pending) return
        if (connected.size + pending.size >= MAX_PEERS) return // batas MAX_PEERS lawan bicara
        val remoteName = discovered[endpointId] ?: return
        val remoteId = remoteName.substringBefore('|')
        if (localId <= remoteId && !fallbackDue.remove(endpointId)) {
            // Giliran sisi lawan. Bila ia tidak menghubungi dalam waktu wajar, kita yang mulai.
            val wait = FALLBACK_CONNECT_MIN_MS + (Math.random() * FALLBACK_CONNECT_JITTER_MS).toLong()
            handler.postDelayed({
                if (active && endpointId in discovered && endpointId !in connected && endpointId !in pending) {
                    fallbackDue += endpointId
                    maybeConnect(endpointId)
                }
            }, wait)
            return
        }

        pending += endpointId
        client.requestConnection(localName, endpointId, lifecycleCallback)
            .addOnFailureListener { e ->
                pending -= endpointId
                if (statusOf(e) != ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT) {
                    scheduleReconnect(endpointId)
                }
            }
    }

    private fun scheduleReconnect(endpointId: String) {
        val wait = RECONNECT_MS + (Math.random() * RECONNECT_JITTER_MS).toLong() // acak: rider yang putus bersamaan tidak bertabrakan lagi
        handler.postDelayed({ if (active && endpointId in discovered) maybeConnect(endpointId) }, wait)
    }

    // ---------------------------------------------------------------- koneksi

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            if (!active || (endpointId !in pending && connected.size + pending.size >= MAX_PEERS)) {
                client.rejectConnection(endpointId)
                return
            }
            pending += endpointId
            discovered.putIfAbsent(endpointId, info.endpointName)
            client.acceptConnection(endpointId, payloadCallback)
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            pending -= endpointId
            if (!active) return
            if (result.status.statusCode == ConnectionsStatusCodes.STATUS_OK) {
                val raw = discovered[endpointId] ?: endpointId
                connected[endpointId] = Peer(
                    endpointId, raw.substringAfter('|'),
                    if ('|' in raw) raw.substringBefore('|') else ""
                )
                publishPeers()
            } else {
                // Gagal/ditolak: bersihkan sisa koneksi setengah jadi sebelum mencoba lagi
                client.disconnectFromEndpoint(endpointId)
                scheduleReconnect(endpointId)
            }
        }

        override fun onDisconnected(endpointId: String) {
            pending -= endpointId
            musicInflight.entries.removeIf { it.value.endpointId == endpointId }
            rttEma.remove(endpointId)
            if (connected.remove(endpointId) != null) publishPeers()
            // Sisa audio/payload dibuang hanya bila tidak ada rider lain: kalau masih ada, membersihkan antrean
            // akan memotong suara rider yang tetap terhubung.
            if (connected.isEmpty()) flushStaleStreams()
            if (active) scheduleReconnect(endpointId)
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        /** Main thread: hanya memilah jenis lalu menaruh ke antrean IO; tanpa parsing/penyalinan berat. */
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (payload.type != Payload.Type.BYTES) return
            val bytes = payload.asBytes() ?: return
            if (bytes.isEmpty()) return
            val msg = Inbound(endpointId, bytes)
            if (bytes[0] == TYPE_AUDIO) audioIn.trySend(msg) else controlIn.trySend(msg)
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            if (update.status != PayloadTransferUpdate.Status.IN_PROGRESS &&
                musicInflight.remove(update.payloadId) != null
            ) {
                musicUpdatesSeen = true
            }
            if (update.status != PayloadTransferUpdate.Status.IN_PROGRESS &&
                inflight.remove(update.payloadId) != null
            ) {
                transferUpdatesSeen = true
            }
        }
    }

    private fun publishPeers() {
        connectedIds = connected.keys.toList()
        peerSnapshot = connected.values.toList()
        callback.onPeersChanged(peerSnapshot)
    }

    // ---------------------------------------------------------------- util

    private fun statusOf(e: Exception): Int = (e as? ApiException)?.statusCode ?: -1

    private fun describe(e: Exception): String = when (statusOf(e)) {
        ConnectionsStatusCodes.STATUS_BLUETOOTH_ERROR ->
            "Bluetooth bermasalah. Pastikan Bluetooth menyala."
        ConnectionsStatusCodes.STATUS_RADIO_ERROR ->
            "Radio Bluetooth/Wi-Fi bermasalah. Nyalakan Bluetooth dan Wi-Fi."
        else -> "Gagal mencari rider di sekitar. Periksa izin, Bluetooth, Wi-Fi, dan lokasi."
    }

    private companion object {
        /**
         * P2P_CLUSTER (M-ke-N): semua rider saling menemukan dan membentuk mesh, jadi 3+ rider bisa bergabung.
         * P2P_POINT_TO_POINT hanya mengizinkan 1 lawan bicara (2 rider): rider ke-3 ditolak terus dan baru masuk
         * setelah putaran coba-ulang yang panjang. Ubah ke true hanya jika pemakaian selalu berdua (bandwidth lebih besar).
         * PENTING: semua perangkat dalam satu rombongan harus memakai strategi yang sama, jadi perbarui aplikasi di semuanya.
         */
        const val POINT_TO_POINT = false
        val STRATEGY: Strategy = if (POINT_TO_POINT) Strategy.P2P_POINT_TO_POINT else Strategy.P2P_CLUSTER
        /** Batas lawan bicara langsung per perangkat (rombongan sampai 7 rider); koneksi Bluetooth/Wi-Fi terbatas. */
        val MAX_PEERS = if (POINT_TO_POINT) 1 else 6

        const val AUDIO_BACKLOG_FRAMES = 16   // 16 x 20 ms = maksimal 320 ms antrean audio masuk
        const val CONTROL_BACKLOG = 256
        const val MAX_INFLIGHT_AUDIO = 12     // frame keluar yang belum terkonfirmasi sebelum frame baru dibuang
        const val INFLIGHT_CANCEL_MS = 500L

        const val SERVICE_ID = "com.turing.rider.intercom"
        const val TYPE_AUDIO: Byte = 1
        const val TYPE_LOCATION: Byte = 2
        const val TYPE_CHAT: Byte = 4
        const val TYPE_PING: Byte = 6
        const val TYPE_PONG: Byte = 7
        const val TYPE_STATUS: Byte = 8
        const val PING_MS = 3_000L
        const val TYPE_MUSIC: Byte = 5 // paket "Dengar bareng": perintah putar + potongan file lagu
        const val MUSIC_STALE_MS = 2_000L
        const val TYPE_LOCATION_SOS: Byte = 3 // layout sama dengan TYPE_LOCATION
        const val LOCATION_FIXED_SIZE = 1 + 8 + 8 + 4 + 4 + 4 + 1 // jenis + lat + lon + arah + kecepatan + warna + panjang nama
        const val MAX_NAME_BYTES = 48
        const val RETRY_MS = 3_000L
        const val RECONNECT_MS = 1_200L
        const val RECONNECT_JITTER_MS = 1_300L
        const val FALLBACK_CONNECT_MIN_MS = 2_500L
        const val FALLBACK_CONNECT_JITTER_MS = 2_000L
        const val MAX_RETRY = 3
    }
}
