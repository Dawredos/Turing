package com.turing.rider.voice

import android.util.Log
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import com.turing.rider.social.FirebaseChat
import org.json.JSONObject

/**
 * Kanal signaling WebRTC lewat Firebase Realtime Database (SDK resmi + listener realtime).
 * Tidak ada audio yang lewat sini: hanya SDP offer/answer dan ICE candidate.
 *
 * Struktur data (di bawah `rooms/<kode>/webrtc`, tercakup Rules `rooms/$room` di README):
 *   peers/<riderId>               = {n: nama, s: id sesi, t: ServerValue.TIMESTAMP}   (kehadiran + detak 15 dtk)
 *   msg/<riderId-tujuan>/<push-id> = {f: pengirim, ss: sesi pengirim, ty: offer|answer|ice, d, m, i, ts}
 *
 * Kedua rider (A dan B) memasang [ChildEventListener] pada `peers`, jadi begitu salah satu masuk ruang yang sama
 * lewat Room Code, yang lain langsung menerima [Listener.onPeerChanged] (tidak ada lagi keadaan "0 rider" yang macet).
 * Pesan dihapus penerima segera setelah dibaca, jadi data yang tersimpan hanya beberapa KB.
 *
 * Semua callback [Listener] dipanggil dari main thread SDK; pemanggil harus memindahkannya ke thread kerjanya sendiri.
 */
internal class FirebaseSignaling(
    private val room: String,
    private val selfId: String,
    private val listener: Listener
) {
    enum class State { CONNECTING, CONNECTED, DISCONNECTED, FAILED }

    interface Listener {
        /** Perubahan status signaling (juga sudah dicatat di logcat, tag [TAG]). */
        fun onStateChanged(state: State, detail: String)
        /** true = tersambung ke server Firebase. */
        fun onConnectionChanged(connected: Boolean)
        /** Selisih jam server - jam ponsel (ms); dikirim setelah tersambung. */
        fun onServerOffset(offsetMs: Long)
        /** Satu rider masuk/berubah ([node] != null) atau keluar ([node] == null). */
        fun onPeerChanged(id: String, node: JSONObject?)
        /** Pesan signaling untuk kita, berurutan menurut push-id (waktu kirim). */
        fun onMessage(key: String, msg: JSONObject)
        /** Galat permanen (mis. Rules menolak akses): sambungan tidak akan pulih sendiri. */
        fun onFatal(message: String)
    }

    private var peersRef: DatabaseReference? = null
    private var inboxRef: DatabaseReference? = null
    private var connectedRef: DatabaseReference? = null
    private var offsetRef: DatabaseReference? = null
    private var connectedListener: ValueEventListener? = null
    private var offsetListener: ValueEventListener? = null
    private var peersListener: ChildEventListener? = null
    private var inboxListener: ChildEventListener? = null

    @Volatile private var running = false
    @Volatile private var connected = false
    @Volatile private var everConnected = false
    @Volatile private var serverOffset: Long? = null
    @Volatile private var lastName = ""
    @Volatile private var lastSession = ""
    private var peerCount = 0

    private fun root(db: com.google.firebase.database.FirebaseDatabase) =
        db.getReference("rooms").child(room).child("webrtc")

    private fun report(state: State, detail: String) {
        val msg = "[$room] ${state.name}: $detail"
        if (state == State.FAILED) Log.e(TAG, msg) else Log.i(TAG, msg)
        listener.onStateChanged(state, detail)
    }

    fun start() {
        if (running) return
        val db = FirebaseChat.database()
        if (db == null) {
            report(State.FAILED, "Firebase belum dikonfigurasi (cek RadarConfig)")
            listener.onFatal("Firebase belum dikonfigurasi")
            return
        }
        running = true
        report(State.CONNECTING, "menyambung ke rooms/$room/webrtc sebagai $selfId")

        val base = root(db)
        val peers = base.child("peers").also { peersRef = it }
        val inbox = base.child("msg").child(selfId).also { inboxRef = it }

        // 1) Status koneksi ke server
        val c = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                if (!running) return
                val up = snapshot.getValue(Boolean::class.java) == true
                connected = up
                if (up) {
                    everConnected = true
                    report(State.CONNECTED, "tersambung ke Firebase")
                    registerPresence()
                    forwardOffset()
                } else {
                    report(if (everConnected) State.DISCONNECTED else State.CONNECTING,
                        if (everConnected) "koneksi Firebase terputus, SDK menyambung ulang" else "menunggu koneksi Firebase")
                }
                listener.onConnectionChanged(up)
            }

            override fun onCancelled(error: DatabaseError) {
                report(State.FAILED, "status koneksi dibatalkan: ${error.code} ${error.message}")
            }
        }
        connectedRef = db.getReference(".info/connected").also { it.addValueEventListener(c) }
        connectedListener = c

        // 2) Jam server (untuk menyaring rider "hantu" dan pesan basi tanpa terpengaruh jam ponsel)
        val o = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                serverOffset = (snapshot.value as? Number)?.toLong()
                forwardOffset()
            }

            override fun onCancelled(error: DatabaseError) = Unit
        }
        offsetRef = db.getReference(".info/serverTimeOffset").also { it.addValueEventListener(o) }
        offsetListener = o

        // 3) Kehadiran rider lain di ruang: terpicu seketika saat rider masuk/keluar/detak
        val p = object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) {
                val id = snapshot.key ?: return
                if (id == selfId) return
                peerCount++
                Log.i(TAG, "[$room] rider MASUK: $id (di ruang: ${peerCount + 1} termasuk kita)")
                listener.onPeerChanged(id, node(snapshot))
            }

            override fun onChildChanged(snapshot: DataSnapshot, previousChildName: String?) {
                val id = snapshot.key ?: return
                if (id != selfId) listener.onPeerChanged(id, node(snapshot))
            }

            override fun onChildRemoved(snapshot: DataSnapshot) {
                val id = snapshot.key ?: return
                if (id == selfId) return
                peerCount = (peerCount - 1).coerceAtLeast(0)
                Log.i(TAG, "[$room] rider KELUAR: $id")
                listener.onPeerChanged(id, null)
            }

            override fun onChildMoved(snapshot: DataSnapshot, previousChildName: String?) = Unit

            override fun onCancelled(error: DatabaseError) = handleCancelled("peers", error)
        }
        peers.addChildEventListener(p)
        peersListener = p

        // 4) Kotak masuk signaling kita: offer / answer / ICE candidate
        val m = object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) {
                val key = snapshot.key ?: return
                val json = node(snapshot) ?: return
                Log.d(TAG, "[$room] pesan masuk ${json.optString("ty")} dari ${json.optString("f")}")
                listener.onMessage(key, json)
            }

            override fun onChildChanged(snapshot: DataSnapshot, previousChildName: String?) = Unit
            override fun onChildRemoved(snapshot: DataSnapshot) = Unit
            override fun onChildMoved(snapshot: DataSnapshot, previousChildName: String?) = Unit
            override fun onCancelled(error: DatabaseError) = handleCancelled("msg", error)
        }
        inbox.addChildEventListener(m)
        inboxListener = m
    }

    private fun handleCancelled(what: String, error: DatabaseError) {
        report(State.FAILED, "listener $what dibatalkan: ${error.code} ${error.message}")
        if (error.code == DatabaseError.PERMISSION_DENIED) {
            listener.onFatal("Firebase menolak akses rooms/$room (periksa Rules database)")
        }
    }

    private fun node(s: DataSnapshot): JSONObject? =
        (s.value as? Map<*, *>)?.let { try { JSONObject(it) } catch (_: Exception) { null } }

    private fun forwardOffset() {
        val off = serverOffset
        if (connected && off != null) listener.onServerOffset(off)
    }

    /** Dipanggil tiap (kembali) tersambung: onDisconnect hanya berlaku per sesi koneksi, jadi harus didaftarkan ulang. */
    private fun registerPresence() {
        val ref = peersRef?.child(selfId) ?: return
        ref.onDisconnect().removeValue()
        if (lastSession.isNotEmpty()) writePresence(ref)
    }

    private fun writePresence(ref: DatabaseReference) {
        val value = mapOf("n" to lastName, "s" to lastSession, "t" to ServerValue.TIMESTAMP)
        ref.setValue(value) { error, _ ->
            if (error != null) {
                report(State.FAILED, "gagal menulis kehadiran: ${error.code} ${error.message}")
                if (error.code == DatabaseError.PERMISSION_DENIED) {
                    listener.onFatal("Firebase menolak penulisan rooms/$room (periksa Rules database)")
                }
            } else {
                Log.d(TAG, "[$room] kehadiran tersimpan")
            }
        }
    }

    /** Umumkan kehadiran (juga berfungsi sebagai detak). Aman dipanggil berulang. */
    fun announce(name: String, session: String) {
        lastName = name
        lastSession = session
        val ref = peersRef?.child(selfId) ?: return
        writePresence(ref)
    }

    /** Kirim satu pesan ke rider [to]. Push-id menjaga urutan kirim; saat offline diantrekan SDK. */
    fun send(to: String, msg: JSONObject) {
        val db = FirebaseChat.database() ?: return
        val map = HashMap<String, Any?>()
        msg.keys().forEach { k -> map[k] = msg.opt(k) }
        root(db).child("msg").child(to).push().setValue(map) { error, _ ->
            if (error != null) Log.w(TAG, "[$room] kirim ${msg.optString("ty")} ke $to gagal: ${error.code} ${error.message}")
            else Log.d(TAG, "[$room] kirim ${msg.optString("ty")} ke $to OK")
        }
    }

    fun deleteMessage(key: String) {
        inboxRef?.child(key)?.removeValue()
    }

    /** Lepas semua listener dan hapus kehadiran kita dari database. */
    fun stop() {
        if (!running) return
        running = false
        peersListener?.let { peersRef?.removeEventListener(it) }
        inboxListener?.let { inboxRef?.removeEventListener(it) }
        connectedListener?.let { connectedRef?.removeEventListener(it) }
        offsetListener?.let { offsetRef?.removeEventListener(it) }
        peersListener = null; inboxListener = null; connectedListener = null; offsetListener = null
        peersRef?.child(selfId)?.let {
            it.onDisconnect().cancel()
            it.removeValue()
        }
        inboxRef?.removeValue()
        connected = false
        Log.i(TAG, "[$room] ${State.DISCONNECTED.name}: signaling dihentikan")
    }

    companion object {
        const val TAG = "MyTuring-Signal"
    }
}
