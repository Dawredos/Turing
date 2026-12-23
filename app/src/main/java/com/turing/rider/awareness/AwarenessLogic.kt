package com.turing.rider.awareness

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Logika murni (tanpa Android) untuk pengumuman otomatis, peringatan jarak, dan kualitas koneksi.
 * Waktu selalu diberikan dari luar (now, ms) sehingga bisa diuji deterministik di JVM.
 */

enum class QualityLevel { UNKNOWN, GOOD, FAIR, POOR }

/** Kualitas jalur audio ke seorang rider. [rttMs] null = belum terukur. */
data class PeerQuality(val level: QualityLevel, val rttMs: Int? = null) {
    companion object {
        val UNKNOWN = PeerQuality(QualityLevel.UNKNOWN, null)

        /** Ambang berlaku untuk suara: <100 ms terasa langsung, >250 ms mulai mengganggu percakapan. */
        fun from(rttMs: Long?, lossPct: Float = 0f): PeerQuality {
            if (rttMs == null || rttMs < 0) return UNKNOWN
            val level = when {
                rttMs < 100 && lossPct < 2f -> QualityLevel.GOOD
                rttMs < 250 && lossPct < 8f -> QualityLevel.FAIR
                else -> QualityLevel.POOR
            }
            return PeerQuality(level, rttMs.coerceAtMost(9_999).toInt())
        }
    }
}

data class BatteryInfo(val levelPct: Int, val charging: Boolean)

/**
 * "X bergabung" / "X terputus". Rentetan event digabung agar tidak membacakan satu per satu:
 *  - bergabung: ditahan [joinBatchMs] lalu dibacakan sekaligus ("A dan B bergabung", "3 rider bergabung").
 *  - terputus : ditahan [leaveDebounceMs]; bila rider kembali dalam waktu itu (BT/Wi-Fi berkedip) tidak diumumkan sama sekali.
 */
class PresenceAnnouncer(
    private val say: (String) -> Unit,
    private val joinBatchMs: Long = 1_500,
    private val leaveDebounceMs: Long = 4_000
) {
    private val known = LinkedHashMap<String, String>()
    private val pendingJoin = LinkedHashMap<String, Pair<String, Long>>()
    private val pendingLeave = LinkedHashMap<String, Pair<String, Long>>()

    @Synchronized
    fun onPeers(current: Map<String, String>, now: Long) {
        for ((id, name) in current) {
            if (id !in known) {
                if (pendingLeave.remove(id) == null) pendingJoin[id] = name to now
            }
            known[id] = name
        }
        for (id in known.keys.toList()) {
            if (id !in current) {
                val name = known.remove(id) ?: continue
                if (pendingJoin.remove(id) == null) pendingLeave[id] = name to now
            }
        }
    }

    @Synchronized
    fun tick(now: Long) {
        flush(pendingJoin, joinBatchMs, now, "bergabung")
        flush(pendingLeave, leaveDebounceMs, now, "terputus")
    }

    private fun flush(map: LinkedHashMap<String, Pair<String, Long>>, holdMs: Long, now: Long, verb: String) {
        if (map.isEmpty()) return
        if (now - map.values.minOf { it.second } < holdMs) return
        val names = map.values.map { it.first }
        map.clear()
        say(phrase(names, verb))
    }

    @Synchronized
    fun reset() { known.clear(); pendingJoin.clear(); pendingLeave.clear() }

    companion object {
        fun phrase(names: List<String>, verb: String): String = when (names.size) {
            1 -> "${names[0]} $verb"
            2 -> "${names[0]} dan ${names[1]} $verb"
            else -> "${names.size} rider $verb"
        }
    }
}

/** Baterai rendah per rider: diumumkan sekali tiap melewati 20%, 10%, 5%; diatur ulang saat diisi daya / naik di atas 25%. */
class LowBatteryLogic(private val say: (String) -> Unit) {
    private val announced = HashMap<String, Int>()

    @Synchronized
    fun onStatus(id: String, name: String, levelPct: Int, charging: Boolean, isSelf: Boolean) {
        if (charging || levelPct > 25) { announced[id] = Int.MAX_VALUE; return }
        val band = BANDS.filter { levelPct <= it }.minOrNull() ?: return
        if (band < (announced[id] ?: Int.MAX_VALUE)) {
            announced[id] = band
            say(if (isSelf) "Baterai Anda tinggal $levelPct persen" else "Baterai $name tinggal $levelPct persen")
        }
    }

    @Synchronized
    fun forget(id: String) { announced.remove(id) }

    @Synchronized
    fun reset() = announced.clear()

    private companion object { val BANDS = listOf(20, 10, 5) }
}

data class FriendPos(val id: String, val name: String, val lat: Double, val lon: Double, val updatedAtMs: Long)

/**
 * Peringatan rider yang terlalu jauh. Mencegah peringatan palsu dari GPS yang meloncat:
 *  - harus melewati ambang terus-menerus selama [sustainMs] sebelum diumumkan;
 *  - diulang paling cepat tiap [rewarnMs];
 *  - posisi lebih tua dari [freshMs] diabaikan (tidak diumumkan apa pun);
 *  - histeresis: "sudah dekat lagi" baru bila jarak < 85% ambang.
 */
class DistanceMonitor(
    private val say: (String) -> Unit,
    private val sustainMs: Long = 8_000,
    private val rewarnMs: Long = 90_000,
    private val freshMs: Long = 30_000
) {
    private class St { var farSince = 0L; var warned = false; var lastWarn = 0L }
    private val st = HashMap<String, St>()

    @Synchronized
    fun evaluate(ownLat: Double, ownLon: Double, friends: List<FriendPos>, thresholdM: Int, now: Long) {
        st.keys.retainAll(friends.map { it.id }.toSet())
        for (f in friends) {
            val s = st.getOrPut(f.id) { St() }
            if (now - f.updatedAtMs > freshMs) { s.farSince = 0L; continue }
            val d = distanceM(ownLat, ownLon, f.lat, f.lon)
            when {
                d > thresholdM -> {
                    if (s.farSince == 0L) s.farSince = now
                    if (now - s.farSince >= sustainMs && (!s.warned || now - s.lastWarn >= rewarnMs)) {
                        s.warned = true; s.lastWarn = now
                        say("${f.name} berjarak ${formatDistance(d)}")
                    }
                }
                d <= thresholdM * 0.85 -> {
                    if (s.warned) say("${f.name} sudah dekat lagi")
                    s.warned = false; s.farSince = 0L
                }
            }
        }
    }

    @Synchronized
    fun reset() = st.clear()

    companion object {
        fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
            val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
            val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
            return 2 * r * atan2(sqrt(a), sqrt(1 - a))
        }

        /** < 1 km dibulatkan ke 50 m ("450 meter"); selebihnya satu desimal koma ("1,2 kilometer"). */
        fun formatDistance(m: Double): String =
            if (m < 1000) "${((m / 50).roundToInt() * 50).coerceAtLeast(50)} meter"
            else "${"%.1f".format(m / 1000.0).replace('.', ',')} kilometer"
    }
}
