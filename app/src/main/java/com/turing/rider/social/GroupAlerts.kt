package com.turing.rider.social

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.Query
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import com.turing.rider.MainActivity
import com.turing.rider.R
import com.turing.rider.radar.RiderProfile
import com.turing.rider.util.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/** Satu peringatan untuk banner: [title] baris tebal, [text] baris kecil. [fromGroup] = datang dari rider lain. */
data class GroupAlert(val title: String, val text: String, val fromGroup: Boolean)

/**
 * Peringatan rombongan (mis. hujan di depan) lewat Firebase: `alerts/<kodeRuang>/<pushId>` = {f, n, m, t}.
 * Kode ruang = [RiderProfile.room], sama dengan Radar & Interkom Internet. Pesan lebih tua dari 3 menit diabaikan.
 */
object GroupAlerts {
    private const val TAG = "GroupAlerts"
    private const val ALERTS = "alerts"
    private const val MAX_AGE_MS = 3 * 60_000L
    private const val NOTIF_BASE = 30_000

    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _banner = MutableSharedFlow<GroupAlert>(extraBufferCapacity = 8)
    /** Banner untuk ditampilkan MainActivity (peringatan sendiri maupun dari rombongan). */
    val banner: SharedFlow<GroupAlert> = _banner.asSharedFlow()

    @Volatile private var serverOffset = 0L
    private var started = false
    private var query: Query? = null
    private var listener: ChildEventListener? = null
    private var attachedRoom = ""
    private val seen = LinkedHashSet<String>()

    fun init(ctx: Context) {
        if (!::appContext.isInitialized) appContext = ctx.applicationContext
    }

    /** Peringatan milik sendiri (tampil di banner perangkat ini). */
    fun postLocal(title: String, text: String) {
        _banner.tryEmit(GroupAlert(title, text, false))
    }

    /** Kirim ke semua rider di ruang yang sama. Gagal diam-diam bila Firebase belum siap. */
    fun send(text: String) {
        val db = FirebaseChat.database() ?: return
        val room = RiderProfile.room.value
        if (room.length !in 6..20) return
        db.getReference(ALERTS).child(room).push().setValue(
            mapOf(
                "f" to RiderProfile.riderId, "n" to RiderProfile.name.value, "m" to text.take(120),
                "t" to ServerValue.TIMESTAMP
            )
        ).addOnSuccessListener { com.turing.rider.push.PushClient.notifyAlert(room, text) }
            .addOnFailureListener { Log.w(TAG, "kirim gagal: ${it.message}") }
    }

    /** Idempoten. Mengikuti perubahan kode ruang. Dipanggil dari MainActivity dan AlertService. */
    @Synchronized
    fun startListening(ctx: Context) {
        init(ctx)
        if (started) return
        val db = FirebaseChat.database() ?: return
        started = true
        db.getReference(".info/serverTimeOffset").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) { serverOffset = s.getValue(Long::class.java) ?: 0L }
            override fun onCancelled(e: DatabaseError) = Unit
        })
        scope.launch { RiderProfile.room.collect { attach(it) } }
    }

    @Synchronized
    private fun attach(room: String) {
        val db = FirebaseChat.database() ?: return
        detach()
        if (room.length !in 6..20) return
        attachedRoom = room
        val q = db.getReference(ALERTS).child(room).limitToLast(3)
        val l = object : ChildEventListener {
            override fun onChildAdded(s: DataSnapshot, prev: String?) = handle(s)
            override fun onChildChanged(s: DataSnapshot, prev: String?) = Unit
            override fun onChildRemoved(s: DataSnapshot) = Unit
            override fun onChildMoved(s: DataSnapshot, prev: String?) = Unit
            override fun onCancelled(e: DatabaseError) {
                Log.w(TAG, "alerts dibatalkan: ${e.message}")
                synchronized(this@GroupAlerts) { if (attachedRoom == room) { detach(); started = false } }
            }
        }
        q.addChildEventListener(l)
        query = q
        listener = l
    }

    @Synchronized
    private fun detach() {
        listener?.let { l -> query?.removeEventListener(l) }
        query = null
        listener = null
        attachedRoom = ""
    }

    private fun handle(s: DataSnapshot) {
        val key = s.key ?: return
        synchronized(this) {
            if (!seen.add(key)) return
            if (seen.size > 40) seen.remove(seen.first())
        }
        val from = s.child("f").getValue(String::class.java).orEmpty()
        val name = s.child("n").getValue(String::class.java).orEmpty().ifBlank { "Rider" }.take(30)
        val msg = s.child("m").getValue(String::class.java).orEmpty().take(120)
        val t = s.child("t").getValue(Long::class.java) ?: 0L
        if (from.isBlank() || from == RiderProfile.riderId || msg.isBlank()) return
        if (t > 0 && System.currentTimeMillis() + serverOffset - t > MAX_AGE_MS) return
        if (!AppSettings.rainAlerts(appContext)) return
        _banner.tryEmit(GroupAlert(msg, name, true))
        if (!AppVisibility.isForeground) notify(key, name, msg)
    }

    /** Notifikasi dari push FCM (aplikasi tertutup). */
    fun showPush(ctx: Context, name: String, msg: String) {
        init(ctx)
        notify("push_${System.currentTimeMillis()}", name, msg)
    }

    private fun notify(key: String, name: String, msg: String) {
        try {
            val ctx = appContext
            ChatNotifier.ensureChannel(ctx)
            val id = NOTIF_BASE + (key.hashCode() and 0xFFF)
            val pi = PendingIntent.getActivity(
                ctx, id, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val n = NotificationCompat.Builder(ctx, ChatNotifier.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_rain)
                .setContentTitle(msg).setContentText(name)
                .setAutoCancel(true).setContentIntent(pi)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .build()
            NotificationManagerCompat.from(ctx).notify(id, n)
        } catch (_: SecurityException) {
            // izin notifikasi belum diberikan
        }
    }
}
