package com.turing.rider.social

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseException
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import com.turing.rider.radar.RadarConfig
import org.json.JSONObject

/**
 * Chat teks lewat Firebase Realtime Database (SDK resmi), BUKAN lewat WebRTC DataChannel.
 *
 * Struktur: `messages/<riderId-penerima>/<idPesan>` = {i: id, f: pengirim, n: nama, m: teks, t: waktu}.
 *  - Pengirim menulis ke kotak masuk penerima. Penulisan bersifat idempoten (id pesan = kunci), jadi kirim ulang aman.
 *  - Penerima mendengarkan kotak masuknya (realtime), menyimpannya di Room, lalu menghapus node tersebut ([ack]).
 *
 * Persistence ([FirebaseDatabase.setPersistenceEnabled]) aktif: pesan yang dikirim saat sinyal buruk/offline
 * masuk antrean lokal (bertahan walau aplikasi ditutup) dan otomatis terkirim begitu koneksi pulih.
 * Callback penyelesaian baru dipanggil setelah SERVER mengonfirmasi, jadi status "terkirim" selalu jujur.
 */
object FirebaseChat {
    private const val APP_NAME = "turing-chat"
    private const val ROOT = "messages"

    private lateinit var appContext: Context
    private var db: FirebaseDatabase? = null
    private var initFailed = false

    private var inboxListener: ChildEventListener? = null
    private var connectedListener: ValueEventListener? = null
    private var listeningFor: String? = null

    val isConfigured: Boolean get() = RadarConfig.FIREBASE_DB_URL.trim().startsWith("https://")

    fun init(context: Context) {
        if (!::appContext.isInitialized) appContext = context.applicationContext
    }

    /** Inisialisasi sekali. setPersistenceEnabled WAJIB sebelum pemakaian database lain di proses ini. */
    @Synchronized
    private fun database(): FirebaseDatabase? {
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
                        .setDatabaseUrl(url)
                        .apply { if (RadarConfig.FIREBASE_API_KEY.isNotBlank()) setApiKey(RadarConfig.FIREBASE_API_KEY) }
                        .build(),
                    APP_NAME
                )
            val instance = FirebaseDatabase.getInstance(app, url)
            try {
                instance.setPersistenceEnabled(true)
            } catch (_: DatabaseException) {
                // Instans sudah dipakai sebelumnya: pengaturan persistence sudah ditetapkan di awal
            }
            db = instance
            instance
        } catch (e: Exception) {
            initFailed = true
            null
        }
    }

    /**
     * Kirim [p] ke kotak masuk rider [to]. [onResult] dipanggil di main thread SETELAH server mengonfirmasi
     * (true) atau menolak (false). Saat offline, penulisan diantrekan SDK dan callback menunggu sampai online.
     */
    fun send(to: String, p: ChatPacket, onResult: (Boolean) -> Unit) {
        val d = database()
        if (d == null) {
            onResult(false)
            return
        }
        val value = mapOf("i" to p.id, "f" to p.from, "n" to p.name, "m" to p.text, "t" to p.ts)
        d.getReference(ROOT).child(to).child(p.id).setValue(value) { error, _ -> onResult(error == null) }
    }

    /**
     * Dengarkan kotak masuk [me] secara realtime. Idempoten.
     * [onPacket] menerima paket + fungsi ack yang harus dipanggil setelah paket tersimpan lokal.
     * [onOnline] dipanggil setiap koneksi ke Firebase (kembali) tersambung, untuk mengirim ulang antrean tertunda.
     */
    @Synchronized
    fun listen(me: String, onPacket: (ChatPacket, ack: () -> Unit) -> Unit, onOnline: () -> Unit) {
        if (me.isBlank() || listeningFor == me) return
        stopListening()
        val d = database() ?: return
        val inbox = d.getReference(ROOT).child(me)
        inbox.keepSynced(true) // simpan salinan lokal: pesan masuk tetap terbaca walau sinyal putus-putus

        val child = object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) {
                val raw = snapshot.value as? Map<*, *>
                val packet = raw?.let { ChatPacket.parse(JSONObject(it).toString()) }
                if (packet == null) {
                    snapshot.ref.removeValue() // node rusak: buang
                } else {
                    onPacket(packet) { snapshot.ref.removeValue() }
                }
            }

            override fun onChildChanged(snapshot: DataSnapshot, previousChildName: String?) = Unit
            override fun onChildRemoved(snapshot: DataSnapshot) = Unit
            override fun onChildMoved(snapshot: DataSnapshot, previousChildName: String?) = Unit
            override fun onCancelled(error: DatabaseError) {
                synchronized(this@FirebaseChat) { listeningFor = null } // mis. Rules menolak: boleh dicoba lagi
            }
        }
        inbox.addChildEventListener(child)
        inboxListener = child

        val connected = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                if (snapshot.getValue(Boolean::class.java) == true) onOnline()
            }

            override fun onCancelled(error: DatabaseError) = Unit
        }
        d.getReference(".info/connected").addValueEventListener(connected)
        connectedListener = connected
        listeningFor = me
    }

    @Synchronized
    fun stopListening() {
        val d = db
        val me = listeningFor
        if (d != null && me != null) {
            val inbox = d.getReference(ROOT).child(me)
            inboxListener?.let { inbox.removeEventListener(it) }
            connectedListener?.let { d.getReference(".info/connected").removeEventListener(it) }
            inbox.keepSynced(false)
        }
        inboxListener = null
        connectedListener = null
        listeningFor = null
    }
}
