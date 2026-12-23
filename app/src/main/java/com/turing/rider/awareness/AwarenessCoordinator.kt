package com.turing.rider.awareness

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap

/**
 * Menggabungkan tiga hal selama interkom aktif, di atas transport mana pun (Nearby, Hotspot, Internet):
 *  1. pengumuman suara: rider bergabung/terputus, baterai rendah (rider lain dan sendiri)
 *  2. peringatan jarak: rider terlalu jauh (posisi dari radar)
 *  3. kualitas koneksi + baterai per rider untuk ditampilkan di daftar rider
 * Semua masukan transport bersifat opsional: bila sebuah transport tidak mengirim RTT/baterai, rider itu tampil "belum terukur".
 */
class AwarenessCoordinator(context: Context, private val host: Host) {

    interface Host {
        /** Kirim status baterai kita ke semua rider lewat transport aktif. */
        fun sendOwnStatus(batteryPct: Int, charging: Boolean)
        /** Posisi sendiri (lat, lon), atau null bila belum ada fix. */
        fun ownLocation(): Pair<Double, Double>?
        /** Posisi rider lain dari radar (Nearby/Hotspot/Internet). */
        fun friends(): List<FriendPos>
        fun publishQuality(map: Map<String, PeerQuality>)
        fun publishBattery(map: Map<String, BatteryInfo>)
    }

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    private val presence = PresenceAnnouncer({ say(it, AwarenessPrefs.joinLeave.value) })
    private val lowBattery = LowBatteryLogic({ say(it, AwarenessPrefs.battery.value) })
    private val distance = DistanceMonitor({ say(it, AwarenessPrefs.distance.value) })

    private val names = ConcurrentHashMap<String, String>()
    private val rtt = ConcurrentHashMap<String, PeerQuality>()
    private val rttAt = ConcurrentHashMap<String, Long>()
    private val battery = ConcurrentHashMap<String, BatteryInfo>()

    @Volatile private var running = false
    private var lastPublishedQ: Map<String, PeerQuality> = emptyMap()
    private var lastPublishedB: Map<String, BatteryInfo> = emptyMap()
    private var lastSentBattery: BatteryInfo? = null
    private var lastSentAt = 0L
    private var tickN = 0

    private fun say(text: String, enabled: Boolean) { if (enabled) Announcer.speak(text) }

    fun start() {
        if (running) return
        running = true
        AwarenessPrefs.init(appContext)
        Announcer.init(appContext)
        tickN = 0
        main.post(ticker)
    }

    fun stop() {
        running = false
        main.removeCallbacks(ticker)
        names.clear(); rtt.clear(); rttAt.clear(); battery.clear()
        presence.reset(); lowBattery.reset(); distance.reset()
        lastSentBattery = null; lastSentAt = 0L
        lastPublishedQ = emptyMap(); lastPublishedB = emptyMap()
        host.publishQuality(emptyMap()); host.publishBattery(emptyMap())
        Announcer.clear()
    }

    // ---------------------------------------------------------------- masukan dari transport (thread mana pun)

    /** Daftar rider terhubung (id -> nama). */
    fun onPeers(peers: Map<String, String>) {
        if (!running) return
        val before = names.keys.toSet()
        val gone = before - peers.keys
        val added = peers.keys - before
        names.clear(); names.putAll(peers)
        gone.forEach { rtt.remove(it); rttAt.remove(it); battery.remove(it); lowBattery.forget(it) }
        presence.onPeers(peers, System.currentTimeMillis())
        if (added.isNotEmpty()) main.post { sendOwnStatus(force = true) } // rider baru: beri tahu baterai kita
    }

    /** RTT (ms) ke satu rider, mis. Nearby. loss opsional. */
    fun onRtt(peerId: String, rttMs: Long, lossPct: Float = 0f) {
        if (!running) return
        rtt[peerId] = PeerQuality.from(rttMs, lossPct)
        rttAt[peerId] = System.currentTimeMillis()
    }

    /** Tabel RTT sekaligus (Hotspot). */
    fun onRtts(map: Map<String, Int>) {
        val now = System.currentTimeMillis()
        for ((id, r) in map) onRtt(id, r.toLong())
        rttAt.entries.removeIf { !map.containsKey(it.key) && now - it.value > STALE_MS * 2 } // bersihkan yang sudah lama hilang
    }

    /** Kualitas lengkap (RTT+loss) dari transport yang sudah menghitungnya (WebRTC). */
    fun onQualities(map: Map<String, PeerQuality>) {
        if (!running) return
        val now = System.currentTimeMillis()
        for ((id, q) in map) { rtt[id] = q; rttAt[id] = now }
    }

    fun onStatus(peerId: String, pct: Int, charging: Boolean) {
        if (!running) return
        battery[peerId] = BatteryInfo(pct, charging)
        lowBattery.onStatus(peerId, names[peerId] ?: "Rider", pct, charging, isSelf = false)
    }

    /** Dipanggil transport saat jalur status baru terbuka (WebRTC): kirim ulang status kita. */
    fun resendStatus() { if (running) main.post { sendOwnStatus(force = true) } }

    // ---------------------------------------------------------------- siklus 1 detik

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            presence.tick(now)
            tickN++
            if (tickN % 2 == 0) {
                checkDistance(now)
                publish(now)
            }
            sendOwnStatus(force = false)
            main.postDelayed(this, 1_000)
        }
    }

    private fun checkDistance(now: Long) {
        if (!AwarenessPrefs.distance.value) return
        val own = host.ownLocation() ?: return
        distance.evaluate(own.first, own.second, host.friends(), AwarenessPrefs.distanceM.value, now)
    }

    private fun publish(now: Long) {
        val q = HashMap<String, PeerQuality>()
        for (id in names.keys) {
            val last = rttAt[id]
            val pq = rtt[id]
            q[id] = when {
                pq == null || last == null -> PeerQuality.UNKNOWN
                now - last > STALE_MS -> PeerQuality(QualityLevel.POOR, null) // tidak ada balasan: jalur bermasalah
                else -> pq
            }
        }
        if (q != lastPublishedQ) { lastPublishedQ = q; host.publishQuality(q) }
        val b = battery.filterKeys { names.containsKey(it) }
        if (b != lastPublishedB) { lastPublishedB = b; host.publishBattery(b) }
    }

    /** Kirim baterai kita bila berubah >= 1%, status mengisi berubah, atau tiap 60 dtk; sekaligus cek baterai sendiri. */
    private fun sendOwnStatus(force: Boolean) {
        val cur = BatteryReader.read(appContext) ?: return
        lowBattery.onStatus(SELF, "Anda", cur.levelPct, cur.charging, isSelf = true)
        val now = System.currentTimeMillis()
        val prev = lastSentBattery
        val changed = prev == null || prev.charging != cur.charging || Math.abs(prev.levelPct - cur.levelPct) >= 1
        if (force || changed || now - lastSentAt >= 60_000) {
            host.sendOwnStatus(cur.levelPct, cur.charging)
            lastSentBattery = cur; lastSentAt = now
        }
    }

    private companion object {
        const val SELF = "__self__"
        const val STALE_MS = 12_000L
    }
}
