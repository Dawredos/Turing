package com.turing.rider.radar

import android.os.SystemClock
import android.util.Log
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import com.turing.rider.location.LocationHub
import com.turing.rider.social.FirebaseChat
import kotlin.math.roundToInt

/**
 * Berbagi posisi realtime di `rooms/<room>` lewat Firebase SDK (database yang sama dengan [FirebaseChat]).
 *
 * Skema node TIDAK berubah: `rooms/<room>/<riderId>` = {la, lo, b, s, n, c, sos?, t}.
 *  - Kirim : [push] -> setValue, `t` = ServerValue.TIMESTAMP, plus onDisconnect().removeValue()
 *            (didaftarkan ulang tiap koneksi tersambung kembali, karena server menghapusnya setelah terpakai).
 *  - Terima: ChildEventListener pada `rooms/<room>`; key "webrtc" (signaling interkom) dan id sendiri diabaikan.
 *
 * Semua fungsi dipanggil dari main thread (callback Firebase juga di main thread).
 * Pasang/lepas lewat [join] / [leave]; tidak ada listener yang tersisa setelah [leave].
 */
class RoomLocationSync(private val callback: Callback) {

    interface Callback {
        /** Daftar teman terbaru (tanpa diri sendiri). Dipanggil seketika saat ada perubahan. */
        fun onFriends(friends: List<Friend>)

        /** Status koneksi Firebase (.info/connected). */
        fun onConnection(connected: Boolean)

        /** Listener dibatalkan server (mis. Rules menolak). */
        fun onError(message: String)
    }

    private var room: String? = null
    private var selfId = ""
    private var roomRef: DatabaseReference? = null
    private var selfRef: DatabaseReference? = null
    private var childListener: ChildEventListener? = null
    private var connectedRef: DatabaseReference? = null
    private var connectedListener: ValueEventListener? = null
    private var offsetRef: DatabaseReference? = null
    private var offsetListener: ValueEventListener? = null

    private var connected = false
    private var serverOffsetMs = 0L // jam server - jam ponsel

    private val friends = LinkedHashMap<String, Friend>()

    val isConfigured: Boolean get() = FirebaseChat.isConfigured
    val isJoined: Boolean get() = room != null
    val isConnected: Boolean get() = connected

    /** @return false jika Firebase belum siap (tidak dikonfigurasi / inisialisasi gagal). */
    fun join(roomCode: String, riderId: String): Boolean {
        if (room == roomCode && selfId == riderId) return true
        leave()
        val db = FirebaseChat.database()
        if (db == null) {
            Log.w(LocationHub.TAG, "join dibatalkan: Firebase belum siap")
            return false
        }
        room = roomCode
        selfId = riderId
        val rRef = db.getReference(ROOMS).child(roomCode)
        roomRef = rRef
        selfRef = rRef.child(riderId)

        val child = object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) = upsert(snapshot)
            override fun onChildChanged(snapshot: DataSnapshot, previousChildName: String?) = upsert(snapshot)
            override fun onChildRemoved(snapshot: DataSnapshot) {
                val key = snapshot.key ?: return
                if (friends.remove("net:$key") != null) {
                    Log.d(LocationHub.TAG, "teman keluar: $key")
                    callback.onFriends(friends.values.toList())
                }
            }
            override fun onChildMoved(snapshot: DataSnapshot, previousChildName: String?) = Unit
            override fun onCancelled(error: DatabaseError) {
                Log.w(LocationHub.TAG, "listener rooms/$roomCode dibatalkan: ${error.code} ${error.message}")
                callback.onError("${error.code}: ${error.message}")
            }
        }
        childListener = child
        rRef.addChildEventListener(child)

        val offset = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                serverOffsetMs = (snapshot.value as? Number)?.toLong() ?: 0L
            }
            override fun onCancelled(error: DatabaseError) = Unit
        }
        offsetListener = offset
        offsetRef = db.getReference(".info/serverTimeOffset").also { it.addValueEventListener(offset) }

        val conn = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val up = snapshot.getValue(Boolean::class.java) == true
                connected = up
                Log.i(LocationHub.TAG, "Firebase .info/connected = $up")
                if (up) armOnDisconnect()
                callback.onConnection(up)
            }
            override fun onCancelled(error: DatabaseError) = Unit
        }
        connectedListener = conn
        connectedRef = db.getReference(".info/connected").also { it.addValueEventListener(conn) }

        Log.i(LocationHub.TAG, "join rooms/$roomCode sebagai $riderId (listener realtime terpasang)")
        return true
    }

    /**
     * Tulis posisi sendiri. Dilewati (dengan log) bila Firebase belum tersambung, supaya tidak ada antrean
     * posisi basi yang membanjir ke teman begitu sinyal pulih.
     * @return true jika penulisan dikirim.
     */
    fun push(fix: RadarFix): Boolean {
        val ref = selfRef ?: return false
        if (!connected) {
            Log.w(LocationHub.TAG, "kirim DILEWATI: Firebase belum tersambung")
            return false
        }
        val value = hashMapOf<String, Any?>(
            "n" to fix.name,
            "c" to fix.color,
            "la" to Math.round(fix.lat * 1e6) / 1e6,
            "lo" to Math.round(fix.lon * 1e6) / 1e6,
            "b" to fix.bearing.roundToInt(),
            "s" to (fix.speedMs * 3.6f).roundToInt(),
            "t" to ServerValue.TIMESTAMP
        )
        if (fix.sos) value["sos"] = 1 // setValue menimpa node, jadi SOS hilang otomatis saat dimatikan

        val started = SystemClock.elapsedRealtime()
        ref.setValue(value, DatabaseReference.CompletionListener { error, _ ->
            val ack = SystemClock.elapsedRealtime() - started
            if (error == null) {
                Log.d(
                    LocationHub.TAG,
                    "kirim OK (ack ${ack} ms): la=${value["la"]} lo=${value["lo"]} s=${value["s"]} b=${value["b"]}" +
                        if (fix.sos) " SOS" else ""
                )
            } else {
                Log.w(LocationHub.TAG, "kirim GAGAL (${ack} ms): ${error.code} ${error.message}")
            }
        })
        return true
    }

    /** Lepas semua listener, batalkan onDisconnect, dan hapus node sendiri. Aman dipanggil berulang. */
    fun leave() {
        val rRef = roomRef
        childListener?.let { l -> rRef?.removeEventListener(l) }
        connectedListener?.let { l -> connectedRef?.removeEventListener(l) }
        offsetListener?.let { l -> offsetRef?.removeEventListener(l) }
        selfRef?.let { ref ->
            try {
                ref.onDisconnect().cancel()
                ref.removeValue()
            } catch (e: Exception) {
                Log.w(LocationHub.TAG, "leave: gagal menghapus node sendiri", e)
            }
        }
        if (room != null) Log.i(LocationHub.TAG, "leave rooms/$room (semua listener dilepas)")
        childListener = null
        connectedListener = null
        offsetListener = null
        roomRef = null
        selfRef = null
        connectedRef = null
        offsetRef = null
        room = null
        selfId = ""
        connected = false
        friends.clear()
    }

    private fun armOnDisconnect() {
        selfRef?.onDisconnect()?.removeValue()?.addOnFailureListener {
            Log.w(LocationHub.TAG, "onDisconnect gagal didaftarkan: ${it.message}")
        }
    }

    private fun upsert(snapshot: DataSnapshot) {
        val key = snapshot.key ?: return
        if (key == WEBRTC_KEY || key == selfId) return
        val la = (snapshot.child("la").value as? Number)?.toDouble()
        val lo = (snapshot.child("lo").value as? Number)?.toDouble()
        if (la == null || lo == null) return

        val now = System.currentTimeMillis()
        val t = (snapshot.child("t").value as? Number)?.toLong()
        val sentLocal = if (t != null) t - serverOffsetMs else now // `t` = jam server -> jam ponsel ini
        val id = "net:$key"
        val friend = Friend(
            id = id,
            name = (snapshot.child("n").value as? String).orEmpty().ifBlank { "Rider" },
            color = (snapshot.child("c").value as? Number)?.toInt()?.takeIf { it != 0 } ?: RadarPalette.forId(key),
            lat = la,
            lon = lo,
            bearing = (snapshot.child("b").value as? Number)?.toFloat() ?: -1f,
            speedKmh = (snapshot.child("s").value as? Number)?.toInt() ?: 0,
            updatedAt = minOf(sentLocal, now),
            sos = (snapshot.child("sos").value as? Number)?.toInt() == 1
        )
        Log.d(
            LocationHub.TAG,
            "terima dari $key: la=$la lo=$lo s=${friend.speedKmh} b=${friend.bearing.roundToInt()} " +
                "latensi=${if (t != null) "${now - sentLocal} ms" else "?"}"
        )
        friends[id] = friend
        callback.onFriends(friends.values.toList())
    }

    private companion object {
        const val ROOMS = "rooms"
        const val WEBRTC_KEY = "webrtc"
    }
}
