package com.turing.rider.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "friends")
data class FriendEntity(
    @PrimaryKey @ColumnInfo(name = "rider_id") val riderId: String,
    val callsign: String,
    val color: Int = 0,
    @ColumnInfo(name = "last_connected") val lastConnectedTime: Long,
    @ColumnInfo(name = "last_seen") val lastSeen: Long = 0L,
    @ColumnInfo(name = "trip_count") val tripCount: Int = 0
)

@Entity(tableName = "chat_messages", indices = [Index("friend_id")])
data class ChatMessageEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "friend_id") val friendId: String,
    val text: String,
    val outgoing: Boolean,
    val timestamp: Long,
    val status: Int,
    @ColumnInfo(name = "is_read") val isRead: Boolean
) {
    companion object {
        const val STATUS_PENDING = 0
        const val STATUS_SENT = 1
        const val STATUS_RECEIVED = 2
        const val STATUS_FAILED = 3
    }
}

@Entity(tableName = "trips")
data class TripEntity(
    @PrimaryKey val id: Long, // = waktu mulai perjalanan; upsert idempotent
    @ColumnInfo(name = "end_time") val endTime: Long,
    @ColumnInfo(name = "distance_m") val distanceM: Float,
    @ColumnInfo(name = "max_speed_kmh") val maxSpeedKmh: Int,
    @ColumnInfo(name = "duration_ms") val durationMs: Long,
    /** Jalur perjalanan (encoded polyline, maks ~300 titik); kosong untuk perjalanan lama. */
    @ColumnInfo(name = "track", defaultValue = "''") val track: String = "",
    /** Nama tujuan bila memakai navigasi. */
    @ColumnInfo(name = "dest", defaultValue = "''") val dest: String = ""
)

data class TripStats(val trips: Int, val distanceM: Double, val durationMs: Long, val maxSpeed: Int)
data class UnreadRow(@ColumnInfo(name = "friend_id") val friendId: String, val n: Int)

@Dao
interface FriendDao {
    @Query("SELECT * FROM friends ORDER BY last_seen DESC, last_connected DESC")
    fun observeAll(): Flow<List<FriendEntity>>

    @Query("SELECT COUNT(*) FROM friends")
    fun observeCount(): Flow<Int>

    @Query("SELECT * FROM friends WHERE rider_id = :id")
    suspend fun get(id: String): FriendEntity?

    @Query("SELECT rider_id FROM friends")
    suspend fun ids(): List<String>

    @Query("SELECT * FROM friends")
    suspend fun all(): List<FriendEntity>

    @Query("DELETE FROM friends WHERE rider_id = :id")
    suspend fun delete(id: String)

    @Upsert
    suspend fun upsert(f: FriendEntity)

    @Query("UPDATE friends SET last_seen = :t WHERE rider_id = :id AND last_seen < :t")
    suspend fun touchSeen(id: String, t: Long)
}

@Dao
interface ChatDao {
    @Query("SELECT * FROM chat_messages WHERE friend_id = :f ORDER BY timestamp ASC")
    fun observe(f: String): Flow<List<ChatMessageEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(m: ChatMessageEntity): Long

    @Query("UPDATE chat_messages SET status = :s WHERE id = :id")
    suspend fun setStatus(id: String, s: Int)

    @Query("SELECT * FROM chat_messages WHERE outgoing = 1 AND status = 0 ORDER BY timestamp ASC")
    suspend fun pending(): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE id = :id")
    suspend fun get(id: String): ChatMessageEntity?

    @Query("DELETE FROM chat_messages WHERE friend_id = :f")
    suspend fun deleteFor(f: String)

    @Query("UPDATE chat_messages SET is_read = 1 WHERE friend_id = :f AND is_read = 0")
    suspend fun markRead(f: String)

    @Query("SELECT * FROM chat_messages WHERE friend_id = :f AND outgoing = 0 AND is_read = 0 ORDER BY timestamp DESC LIMIT 5")
    suspend fun unread(f: String): List<ChatMessageEntity>

    @Query("SELECT friend_id, COUNT(*) AS n FROM chat_messages WHERE outgoing = 0 AND is_read = 0 GROUP BY friend_id")
    fun observeUnread(): Flow<List<UnreadRow>>
}

@Dao
interface TripDao {
    @Upsert
    suspend fun upsert(t: TripEntity)

    @Query("SELECT * FROM trips ORDER BY id DESC LIMIT :n")
    fun observeRecent(n: Int): Flow<List<TripEntity>>

    @Query("SELECT COUNT(*) AS trips, COALESCE(SUM(distance_m),0) AS distanceM, COALESCE(SUM(duration_ms),0) AS durationMs, COALESCE(MAX(max_speed_kmh),0) AS maxSpeed FROM trips")
    fun observeStats(): Flow<TripStats>

    @Query("SELECT * FROM trips WHERE id BETWEEN :from AND :to ORDER BY id DESC")
    fun observeBetween(from: Long, to: Long): Flow<List<TripEntity>>

    @Query("SELECT * FROM trips WHERE id = :id")
    suspend fun byId(id: Long): TripEntity?

    @Query("SELECT * FROM trips ORDER BY id DESC LIMIT :n")
    suspend fun recent(n: Int): List<TripEntity>

    @Query("DELETE FROM trips")
    suspend fun clear()
}
