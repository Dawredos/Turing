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
    private lateinit var chatDao: com.turing.rider.data.ChatDao
    private var removedPrefs: android.content.SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastWrite = ConcurrentHashMap<String, Long>()

    fun init(ctx: Context) {
        if (!::dao.isInitialized) {
            val db = TuringDatabase.get(ctx)
            dao = db.friendDao()
            chatDao = db.chatDao()
            removedPrefs = ctx.applicationContext.getSharedPreferences("myturing_removed_friends", Context.MODE_PRIVATE)
        }
    }

    val friends: Flow<List<FriendEntity>> get() = dao.observeAll()

    /** Auto-simpan: dipanggil saat rider terhubung via NearbyIntercom/WebRTC, muncul segar di Radar, atau mengirim chat. */
    fun onPaired(
        riderId: String, callsign: String, color: Int = 0, seenAt: Long = System.currentTimeMillis(),
        explicit: Boolean = false
    ) {
        if (riderId.isBlank() || riderId == RiderProfile.riderId) return
        // Teman yang sudah dihapus tidak disimpan otomatis lagi; hanya "Tambah teman" (explicit) yang memulihkannya
        if (isRemoved(riderId)) {
            if (!explicit) return
            removedPrefs?.edit()?.remove(riderId)?.apply()
        }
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

    private fun isRemoved(id: String) = removedPrefs?.contains(id) == true

    /** Hapus teman beserta riwayat chat di HP ini, dan jangan simpan otomatis lagi. */
    fun remove(riderId: String) {
        removedPrefs?.edit()?.putLong(riderId, System.currentTimeMillis())?.apply()
        lastWrite.remove(riderId)
        scope.launch {
            dao.delete(riderId)
            chatDao.deleteFor(riderId)
            com.turing.rider.account.AccountManager.markDirty()
        }
    }

    fun touchSeen(riderId: String, t: Long) {
        scope.launch { dao.touchSeen(riderId, t) }
    }
}
