package com.turing.rider.social

import android.content.Context
import com.turing.rider.data.ChatMessageEntity
import com.turing.rider.data.TuringDatabase
import com.turing.rider.radar.InternetRadarClient
import com.turing.rider.radar.RadarConfig
import com.turing.rider.radar.RiderProfile
import com.turing.rider.service.IntercomStateHolder
import com.turing.rider.service.IntercomStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

data class IncomingChat(val friendId: String, val callsign: String, val text: String, val id: String)

/**
 * Chat teks. Jalur pengiriman:
 *  1. Nearby (P2P) bila rider terhubung langsung.
 *  2. Firebase Realtime Database ([FirebaseChat]): tersimpan, tersinkron realtime, dan antrean offline otomatis.
 * Tidak ada lagi chat lewat WebRTC DataChannel. Presence/detak tetap lewat REST ([InternetRadarClient]).
 */
object ChatRepository {
    const val MAX_LEN = 500
    private const val IDLE_MS = 10_000L
    private const val BEAT_EVERY = 4      // x12 dtk ~ detak presence 48 dtk
    private const val PRESENCE_EVERY = 3  // x12 dtk ~ ambil presence teman 36 dtk

    private lateinit var db: TuringDatabase
    private val dao get() = db.chatDao()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val internet = InternetRadarClient(RadarConfig.FIREBASE_DB_URL) // hanya presence
    private var syncJob: Job? = null
    private var listening = false

    private val _incoming = MutableSharedFlow<IncomingChat>(extraBufferCapacity = 16)
    val incoming: SharedFlow<IncomingChat> = _incoming.asSharedFlow()

    /** Friend yang chat-nya sedang terbuka (tidak perlu banner/notifikasi). */
    @Volatile
    var activeChatId: String? = null

    /** Dipasang IntercomService saat P2P aktif; false jika rider tidak terhubung secara nearby. */
    @Volatile
    var nearbySend: ((riderId: String, json: ByteArray) -> Boolean)? = null

    fun init(ctx: Context) {
        if (!::db.isInitialized) db = TuringDatabase.get(ctx)
        FirebaseChat.init(ctx)
    }

    fun messages(friendId: String) = dao.observe(friendId)
    val unreadCounts get() = dao.observeUnread().map { rows -> rows.associate { it.friendId to it.n } }
    suspend fun unread(friendId: String) = dao.unread(friendId).asReversed()
    suspend fun markRead(friendId: String) = dao.markRead(friendId)
    fun markReadAsync(friendId: String) { scope.launch { dao.markRead(friendId) } }

    fun send(friendId: String, raw: String, onDone: () -> Unit = {}) {
        val text = raw.trim().take(MAX_LEN)
        if (text.isEmpty()) { onDone(); return }
        scope.launch {
            val m = ChatMessageEntity(
                UUID.randomUUID().toString().replace("-", ""), friendId, text, true,
                System.currentTimeMillis(), ChatMessageEntity.STATUS_PENDING, true
            )
            dao.insert(m)
            deliver(m)
            onDone()
        }
    }

    /**
     * Nearby bila rider terhubung langsung; jika tidak, tulis ke Firebase. Saat sinyal buruk SDK mengantrekan
     * penulisan dan baru mengonfirmasi setelah server menerima, jadi status tetap "tertunda" sampai benar-benar terkirim.
     */
    private suspend fun deliver(m: ChatMessageEntity) {
        val pkt = ChatPacket(m.id, RiderProfile.riderId, RiderProfile.name.value, m.text, m.timestamp)
        val viaNearby = nearbySend?.invoke(m.friendId, pkt.toJson().toByteArray(Charsets.UTF_8)) == true
        if (viaNearby) {
            dao.setStatus(m.id, ChatMessageEntity.STATUS_SENT)
            return
        }
        FirebaseChat.send(m.friendId, pkt) { ok ->
            if (ok) scope.launch { dao.setStatus(m.id, ChatMessageEntity.STATUS_SENT) }
        }
    }

    /** Kirim ulang pesan yang masih tertunda. Aman diulang: penulisan Firebase idempoten (kunci = id pesan). */
    private fun redeliverPending() {
        scope.launch { dao.pending().forEach { deliver(it) } }
    }

    private fun onFirebasePacket(p: ChatPacket, ack: () -> Unit) {
        scope.launch {
            try {
                onIncoming(p)
                ack() // hapus dari kotak masuk hanya setelah tersimpan lokal
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // tetap di kotak masuk: dicoba lagi saat listener dipasang berikutnya
            }
        }
    }

    /** Pasang/lepas listener realtime sesuai kebutuhan (aplikasi tampil atau interkom aktif). */
    private fun setListening(on: Boolean) {
        if (on) {
            // listen() idempoten: dipanggil tiap siklus agar listener terpasang lagi jika sempat dibatalkan server
            FirebaseChat.listen(RiderProfile.riderId, { p, ack -> onFirebasePacket(p, ack) }, { redeliverPending() })
            if (!listening) redeliverPending()
        } else if (listening) {
            FirebaseChat.stopListening()
        }
        listening = on
    }

    fun onNearbyPacket(bytes: ByteArray) {
        ChatPacket.parse(bytes)?.let { p -> scope.launch { onIncoming(p) } }
    }

    private suspend fun onIncoming(p: ChatPacket) {
        if (p.from == RiderProfile.riderId) return
        val now = System.currentTimeMillis()
        val row = ChatMessageEntity(
            p.id, p.from, p.text.take(MAX_LEN), false, now,
            ChatMessageEntity.STATUS_RECEIVED, isRead = activeChatId == p.from
        )
        if (dao.insert(row) == -1L) return // duplikat
        val name = p.name.ifBlank { "Rider" }
        FriendRepository.onPaired(p.from, name)
        FriendRepository.touchSeen(p.from, now)
        _incoming.emit(IncomingChat(p.from, name, row.text, p.id))
    }

    private fun shouldRun() =
        AppVisibility.isForeground || IntercomStateHolder.state.value.status != IntercomStatus.OFF

    /** Idempoten. Jalan hanya saat aplikasi tampil atau IntercomService aktif (hemat kuota/baterai). */
    fun startSync() {
        if (syncJob?.isActive == true) return
        syncJob = scope.launch {
            var tick = 0
            while (isActive) {
                val run = shouldRun() && FirebaseChat.isConfigured
                setListening(run)
                if (!run) { delay(IDLE_MS); continue }
                try {
                    val me = RiderProfile.riderId
                    if (tick % BEAT_EVERY == 0) internet.beat(me, RiderProfile.name.value)
                    if (tick % PRESENCE_EVERY == 0) refreshPresence()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // coba lagi pada siklus berikutnya
                }
                tick++
                delay(RadarConfig.INTERNET_SYNC_INTERVAL_MS)
            }
        }
    }

    private suspend fun refreshPresence() {
        val friendDao = db.friendDao()
        val ids = friendDao.ids().take(30)
        if (ids.isEmpty()) return
        internet.presence(ids).forEach { (id, t) -> friendDao.touchSeen(id, t) }
    }
}
