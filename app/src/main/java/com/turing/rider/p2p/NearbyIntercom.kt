package com.turing.rider.p2p

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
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
import java.nio.ByteBuffer
import java.util.UUID

/** Rider lain yang sedang terhubung lewat P2P. */
data class Peer(val id: String, val name: String, val riderId: String = "")

/**
 * Interkom P2P offline lewat Google Nearby Connections (Strategy.P2P_CLUSTER).
 *
 * - Setiap perangkat sekaligus beriklan (advertise) dan mencari (discover): koneksi terbentuk otomatis.
 * - Menghindari tabrakan permintaan koneksi: hanya sisi dengan ID lebih besar yang memanggil requestConnection.
 * - Koneksi masuk diterima otomatis (rombongan sendiri, tanpa dialog konfirmasi saat berkendara).
 * - Audio dikirim sebagai Payload BYTES (satu frame 20 ms per payload) ke semua rider terhubung.
 * - Posisi GPS (Radar Rombongan) dikirim lewat koneksi yang sama sebagai Payload BYTES kecil (±30 byte + nama).
 *   Byte pertama setiap payload = jenis: [TYPE_AUDIO] atau [TYPE_LOCATION].
 *
 * Semua callback Nearby berjalan di main thread. [broadcast] aman dipanggil dari thread audio.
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
    }

    private val client: ConnectionsClient = Nearby.getConnectionsClient(context.applicationContext)
    private val handler = Handler(Looper.getMainLooper())

    // riderId permanen + callsign, agar rider dikenali lintas sesi (Teman & Chat)
    private val localId = RiderProfile.riderId.ifBlank { UUID.randomUUID().toString().take(10) }
    private val localName get() = "$localId|${RiderProfile.name.value}"

    private val discovered = HashMap<String, String>()   // endpointId -> endpointName
    private val pending = HashSet<String>()              // sedang proses menyambung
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
        startAdvertising()
        startDiscovery()
    }

    /** Hentikan iklan, pencarian, dan putuskan semua koneksi P2P. */
    fun stop() {
        if (!active && connected.isEmpty()) return
        active = false
        handler.removeCallbacksAndMessages(null)
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        discovered.clear()
        pending.clear()
        connected.clear()
        connectedIds = emptyList()
        peerSnapshot = emptyList()
        callback.onPeersChanged(emptyList())
    }

    /** Kirim satu frame PCM ke semua rider terhubung. Dipanggil dari thread audio. */
    fun broadcast(pcm: ByteArray) {
        val ids = connectedIds
        if (ids.isEmpty()) return
        val buf = ByteArray(pcm.size + 1)
        buf[0] = TYPE_AUDIO
        System.arraycopy(pcm, 0, buf, 1, pcm.size)
        client.sendPayload(ids, Payload.fromBytes(buf))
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
        val options = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.startAdvertising(localName, SERVICE_ID, lifecycleCallback, options)
            .addOnFailureListener { e ->
                if (statusOf(e) == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING) return@addOnFailureListener
                if (!active) return@addOnFailureListener
                callback.onError(describe(e))
                if (++advRetry <= MAX_RETRY) handler.postDelayed({ if (active) startAdvertising() }, RETRY_MS)
            }
    }

    private fun startDiscovery() {
        val options = DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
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
        val remoteName = discovered[endpointId] ?: return
        val remoteId = remoteName.substringBefore('|')
        if (localId <= remoteId) return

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
        handler.postDelayed({ if (active && endpointId in discovered) maybeConnect(endpointId) }, RETRY_MS)
    }

    // ---------------------------------------------------------------- koneksi

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            if (!active) {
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
                scheduleReconnect(endpointId)
            }
        }

        override fun onDisconnected(endpointId: String) {
            pending -= endpointId
            if (connected.remove(endpointId) != null) publishPeers()
            if (active) scheduleReconnect(endpointId)
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (payload.type != Payload.Type.BYTES) return
            val bytes = payload.asBytes() ?: return
            if (bytes.isEmpty()) return
            when (bytes[0]) {
                TYPE_AUDIO -> callback.onAudioReceived(endpointId, bytes.copyOfRange(1, bytes.size))
                TYPE_CHAT -> callback.onChatReceived(endpointId, bytes.copyOfRange(1, bytes.size))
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

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) = Unit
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
        const val SERVICE_ID = "com.turing.rider.intercom"
        const val TYPE_AUDIO: Byte = 1
        const val TYPE_LOCATION: Byte = 2
        const val TYPE_CHAT: Byte = 4
        const val TYPE_LOCATION_SOS: Byte = 3 // layout sama dengan TYPE_LOCATION
        const val LOCATION_FIXED_SIZE = 1 + 8 + 8 + 4 + 4 + 4 + 1 // jenis + lat + lon + arah + kecepatan + warna + panjang nama
        const val MAX_NAME_BYTES = 48
        const val RETRY_MS = 3_000L
        const val MAX_RETRY = 3
    }
}
