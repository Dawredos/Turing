package com.turing.rider.social

import android.content.Context
import com.turing.rider.data.FriendDao
import com.turing.rider.data.FriendEntity
import com.turing.rider.data.TuringDatabase
import com.turing.rider.radar.RadarPalette
import com.turing.rider.radar.RiderProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

object FriendRepository {
    private const val THROTTLE_MS = 60_000L
    private const val TOURING_GAP_MS = 6 * 3_600_000L // jeda >6 jam = sesi touring baru

    private lateinit var dao: FriendDao
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastWrite = ConcurrentHashMap<String, Long>()

    fun init(ctx: Context) {
        if (!::dao.isInitialized) dao = TuringDatabase.get(ctx).friendDao()
    }

    val friends: Flow<List<FriendEntity>> get() = dao.observeAll()

    /** Auto-simpan: dipanggil saat rider terhubung via NearbyIntercom/WebRTC, muncul segar di Radar, atau mengirim chat. */
    fun onPaired(riderId: String, callsign: String, color: Int = 0, seenAt: Long = System.currentTimeMillis()) {
        if (riderId.isBlank() || riderId == RiderProfile.riderId) return
        val now = System.currentTimeMillis()
        val prev = lastWrite[riderId]
        if (prev != null && now - prev < THROTTLE_MS) return
        lastWrite[riderId] = now
        scope.launch {
            val old = dao.get(riderId)
            val newTouring = old == null || now - old.lastConnectedTime > TOURING_GAP_MS
            dao.upsert(
                FriendEntity(
                    riderId = riderId,
                    callsign = callsign.ifBlank { old?.callsign ?: "Rider" },
                    color = if (color != 0) color else old?.color ?: RadarPalette.forId(riderId),
                    lastConnectedTime = now,
                    lastSeen = maxOf(seenAt, old?.lastSeen ?: 0L),
                    tripCount = (old?.tripCount ?: 0) + if (newTouring) 1 else 0
                )
            )
        }
    }

    fun touchSeen(riderId: String, t: Long) {
        scope.launch { dao.touchSeen(riderId, t) }
    }
}
