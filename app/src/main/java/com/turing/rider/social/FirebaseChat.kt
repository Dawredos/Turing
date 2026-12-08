package com.turing.rider.social

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseException
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.Query
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import com.turing.rider.radar.RadarConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * Chat teks lewat Firebase Realtime Database (SDK resmi), BUKAN lewat WebRTC DataChannel.
 *
 * Struktur:
 *  - `chats/<roomCode>/messages/<pushId>` = {i: id, f: pengirim, n: nama, m: teks, t: ServerValue.TIMESTAMP}
 *    `roomCode` = kode ruang chat 1-lawan-1, deterministik dari dua riderId ([roomCode]).
 *    `<pushId>` dibuat dengan push() ([newMessageKey]) dan dipakai sebagai id pesan, jadi kirim ulang idempoten.
 *  - `inbox/<riderId-penerima>/<roomCode>` = {f, n, t}: petunjuk agar penerima yang belum menyimpan pengirim
 *    sebagai teman tetap menemukan ruang chat-nya. Dihapus penerima setelah ruang terpasang.
 *
 * Persistence ([FirebaseDatabase.setPersistenceEnabled]) diaktifkan di [TuringApp.onCreate] lewat [init]:
 * pesan yang dikirim saat offline masuk antrean lokal dan otomatis terkirim begitu koneksi pulih.
 * Callback penyelesaian baru dipanggil setelah SERVER mengonfirmasi, jadi status "Terkirim" selalu jujur.
 */
object FirebaseChat {
    private const val TAG = "FirebaseChat"
    private const val APP_NAME = "turing-chat"
    private const val CHATS = "chats"
    private const val INBOX = "inbox"
    private const val HISTORY_LIMIT = 100
    private const val CACHE_BYTES = 20L * 1024 * 1024

    private lateinit var appContext: Context

    @Volatile private var db: FirebaseDatabase? = null
    @Volatile private var initFailed = false

    private class RoomListener(val query: Query, val listener: ChildEventListener)

    private val rooms = HashMap<String, RoomListener>()
    private var inboxQuery: Query? = null
    private var inboxListener: ChildEventListener? = null
    private var connectedListener: ValueEventListener? = null
    private var listeningFor: String? = null

    val isConfigured: Boolean get() = RadarConfig.FIREBASE_DB_URL.trim().startsWith("https://")

    /**
     * Dipanggil dari Application.onCreate: menyiapkan FirebaseApp + setPersistenceEnabled(true) SEBELUM
     * ada pemakaian database lain di proses ini (syarat SDK; jika terlambat, SDK melempar DatabaseException).
     */
    fun init(context: Context) {
        if (!::appContext.isInitialized) appContext = context.applicationContext
        database()
    }

    @Synchronized
    internal fun database(): FirebaseDatabase? {
        db?.let { return it }
        if (initFailed || !isConfigured || !::appContext.isInitialized) return null
        return try {
            val url = RadarConfig.FIREBASE_DB_URL.trim().trimEnd('/')
            val existing = FirebaseApp.getApps(appContext)
            val app = existing.firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
                ?: existing.firstOrNull { it.name == APP_NAME }
                ?: FirebaseApp.initializeApp(
                    appContext,
                    FirebaseOptions.Builder()
                        .setApplicationId(RadarConfig.FIREBASE_APP_ID)
                        .setProjectId(RadarConfig.FIREBASE_PROJECT_ID)
                        .setGcmSenderId(RadarConfig.FIREBASE_SENDER_ID)
                        .setDatabaseUrl(url)
                        .apply { if (RadarConfig.FIREBASE_API_KEY.isNotBlank()) setApiKey(RadarConfig.FIREBASE_API_KEY) }
                        .build(),
                    APP_NAME
                )
            val instance = FirebaseDatabase.getInstance(app, url)
            try {
                instance.setPersistenceEnabled(true)
                instance.setPersistenceCacheSizeBytes(CACHE_BYTES)
                Log.i(TAG, "Firebase siap, persistence offline AKTIF")
            } catch (e: DatabaseException) {
                // Instans sudah dipakai sebelumnya: persistence sudah ditetapkan di awal
                Log.w(TAG, "setPersistenceEnabled dilewati: ${e.message}")
            }
            db = instance
            instance
        } catch (e: Exception) {
            initFailed = true
            Log.e(TAG, "Inisialisasi Firebase gagal", e)
            null
        }
    }

    internal fun auth(): FirebaseAuth? = try {
        database()?.let { FirebaseAuth.getInstance(it.app) }
    } catch (e: Exception) {
        null
    }

    /**
     * Login anonim Firebase (uid tetap per instalasi). Dipakai Rules `handles`/`profiles`/`invites` untuk menentukan
     * pemilik data. null bila gagal (offline, atau "Anonymous" belum diaktifkan di Firebase Console).
     */
    suspend fun ensureAuth(): String? {
        val d = database() ?: return null
        val auth = try { FirebaseAuth.getInstance(d.app) } catch (e: Exception) { return null }
        auth.currentUser?.let { return it.uid }
        return withTimeoutOrNull(10_000L) {
            suspendCancellableCoroutine<String?> { c ->
                auth.signInAnonymously().addOnCompleteListener { t ->
                    if (!t.isSuccessful) Log.w(TAG, "Login anonim gagal: ${t.exception?.message}")
                    if (c.isActive) c.resume(if (t.isSuccessful) t.result?.user?.uid else null)
                }
            }
        }
    }

    /** Kode ruang chat 1-lawan-1: sama untuk kedua rider (urutan id tidak berpengaruh). */
    fun roomCode(a: String, b: String): String = if (a <= b) "${a}_$b" else "${b}_$a"

    /** push() lokal (tanpa jaringan): kunci unik berurut waktu, dipakai sebagai id pesan. null jika Firebase tidak siap. */
    fun newMessageKey(me: String, friendId: String): String? =
        database()?.getReference(CHATS)?.child(roomCode(me, friendId))?.child("messages")?.push()?.key

    /**
     * Tulis pesan [p] ke `chats/<roomCode>/messages/<p.id>` dengan `ServerValue.TIMESTAMP`.
     * [onResult] dipanggil di main thread SETELAH server mengonfirmasi (error == null) atau menolak (error != null).
     * Saat offline, penulisan diantrekan SDK dan callback baru dipanggil setelah online.
     */
    fun send(to: String, p: ChatPacket, onResult: (error: String?) -> Unit) {
        val d = database()
        if (d == null) {
            onResult("Firebase belum dikonfigurasi")
            return
        }
        val room = roomCode(p.from, to)
        val message = mapOf(
            "i" to p.id, "f" to p.from, "n" to p.name, "m" to p.text,
            "t" to ServerValue.TIMESTAMP
        )
        val hint = mapOf("f" to p.from, "n" to p.name, "t" to ServerValue.TIMESTAMP)
        // Satu penulisan atomik: pesan + petunjuk kotak masuk penerima
        val updates = hashMapOf<String, Any?>(
            "$CHATS/$room/messages/${p.id}" to message,
            "$INBOX/$to/$room" to hint
        )
        Log.d(TAG, "send -> chats/$room/messages/${p.id}")
        d.reference.updateChildren(updates) { error, _ ->
            if (error == null) {
                Log.d(TAG, "send OK ${p.id}")
                onResult(null)
            } else {
                Log.w(TAG, "send GAGAL ${p.id}: ${error.code} ${error.message}")
                onResult("${error.code}: ${error.message}")
            }
        }
    }

    /**
     * Dengarkan semua ruang chat [me] dengan [friendIds] + kotak masuk, secara realtime. Idempoten:
     * dipanggil berulang untuk menambah ruang teman baru / memasang ulang listener yang dibatalkan.
     * [onPacket] menerima paket dari ruang mana pun (sudah berurut menurut waktu server).
     * [onDiscovered] dipanggil bila rider yang belum jadi teman mengirim pesan.
     * [onOnline] dipanggil setiap koneksi ke Firebase (kembali) tersambung, untuk mengirim ulang antrean tertunda.
     */
    @Synchronized
    fun listen(
        me: String,
        friendIds: Collection<String>,
        onPacket: (ChatPacket) -> Unit,
        onDiscovered: (riderId: String, name: String) -> Unit,
        onOnline: () -> Unit
    ) {
        if (me.isBlank()) return
        val d = database() ?: return
        if (listeningFor != null && listeningFor != me) stopListening()

        if (listeningFor == null) {
            val inbox = d.getReference(INBOX).child(me)
            val inboxChild = object : ChildEventListener {
                override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) {
                    val room = snapshot.key ?: return
                    val from = snapshot.child("f").getValue(String::class.java).orEmpty()
                    val name = snapshot.child("n").getValue(String::class.java).orEmpty()
                    if (from.isNotBlank() && from != me) {
                        attachRoom(room, onPacket)
                        onDiscovered(from, name)
                    }
                    snapshot.ref.removeValue() // petunjuk sudah dipakai
                }

                override fun onChildChanged(snapshot: DataSnapshot, previousChildName: String?) {
                    onChildAdded(snapshot, previousChildName)
                }

                override fun onChildRemoved(snapshot: DataSnapshot) = Unit
                override fun onChildMoved(snapshot: DataSnapshot, previousChildName: String?) = Unit
                override fun onCancelled(error: DatabaseError) {
                    Log.w(TAG, "inbox dibatalkan: ${error.message}")
                    synchronized(this@FirebaseChat) { listeningFor = null } // dicoba lagi di siklus berikutnya
                }
            }
            inbox.addChildEventListener(inboxChild)
            inboxQuery = inbox
            inboxListener = inboxChild

            val connected = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val up = snapshot.getValue(Boolean::class.java) == true
                    Log.i(TAG, "Firebase .info/connected = $up")
                    if (up) onOnline()
                }

                override fun onCancelled(error: DatabaseError) = Unit
            }
            d.getReference(".info/connected").addValueEventListener(connected)
            connectedListener = connected
            listeningFor = me
        }

        friendIds.forEach { id -> if (id.isNotBlank() && id != me) attachRoom(roomCode(me, id), onPacket) }
    }

    /** Pasang listener pesan untuk satu ruang (idempoten). 100 pesan terakhir; selanjutnya realtime. */
    @Synchronized
    private fun attachRoom(room: String, onPacket: (ChatPacket) -> Unit) {
        if (rooms.containsKey(room)) return
        val d = database() ?: return
        val query = d.getReference(CHATS).child(room).child("messages").limitToLast(HISTORY_LIMIT)
        val listener = object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) {
                val raw = snapshot.value as? Map<*, *> ?: return
                val packet = try {
                    ChatPacket.parse(JSONObject(raw).put("i", snapshot.key).toString())
                } catch (e: Exception) {
                    null
                }
                if (packet != null) onPacket(packet)
            }

            override fun onChildChanged(snapshot: DataSnapshot, previousChildName: String?) = Unit
            override fun onChildRemoved(snapshot: DataSnapshot) = Unit
            override fun onChildMoved(snapshot: DataSnapshot, previousChildName: String?) = Unit
            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "ruang $room dibatalkan: ${error.message}")
                synchronized(this@FirebaseChat) { rooms.remove(room) } // dipasang ulang di siklus berikutnya
            }
        }
        query.addChildEventListener(listener)
        rooms[room] = RoomListener(query, listener)
        Log.d(TAG, "listen chats/$room/messages")
    }

    @Synchronized
    fun stopListening() {
        val d = db
        rooms.values.forEach { it.query.removeEventListener(it.listener) }
        rooms.clear()
        inboxListener?.let { l -> inboxQuery?.removeEventListener(l) }
        connectedListener?.let { d?.getReference(".info/connected")?.removeEventListener(it) }
        inboxQuery = null
        inboxListener = null
        connectedListener = null
        listeningFor = null
    }
}
