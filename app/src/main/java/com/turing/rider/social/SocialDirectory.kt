package com.turing.rider.social

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.MutableData
import com.google.firebase.database.ServerValue
import com.google.firebase.database.Transaction
import com.google.firebase.database.ValueEventListener
import com.turing.rider.MainActivity
import com.turing.rider.R
import com.turing.rider.radar.RadarPalette
import com.turing.rider.radar.RiderProfile
import com.turing.rider.service.IntercomService
import com.turing.rider.service.IntercomStateHolder
import com.turing.rider.service.IntercomStatus
import com.turing.rider.service.IntercomTransport
import com.turing.rider.util.PermissionHelper
import org.json.JSONObject
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * ID teman (handle), profil publik, tambah teman lewat ID, dan undangan masuk interkom.
 *
 * Firebase RTDB:
 *  - `handles/<id-huruf-kecil>` = {rid, u, ts}  -> pemilik ID. Diklaim dengan transaksi; `u` = uid login anonim.
 *  - `profiles/<riderId>`       = {u, h, n, c, b, a, t} -> nama, warna, bio, foto kecil (Base64); `u` = uid pemilik.
 *  - `invites/<riderId-penerima>/<pushId>` = {k: "invite"|"friend", f, n, room, t}. Dihapus penerima setelah dibaca.
 *
 * `riderId` tetap kunci internal (ruang chat dll.), ID teman hanyalah nama publik yang bisa diganti.
 * Kepemilikan dijaga SERVER lewat Rules + login anonim ([FirebaseChat.ensureAuth]): hanya pemilik `u` yang boleh mengubah/hapus.
 */
object SocialDirectory {
    private const val TAG = "SocialDirectory"
    private const val PREFS = "myturing_social"
    private const val K_HANDLE = "handle"
    private const val K_CLAIMED = "handle_claimed"
    private const val K_BIO = "bio"
    private const val K_AVATAR = "avatar"
    private const val HANDLES = "handles"
    private const val PROFILES = "profiles"
    private const val INVITES = "invites"
    private const val TIMEOUT_MS = 10_000L
    private const val INVITE_TTL_MS = 15 * 60_000L
    private const val NOTIF_BASE = 20_000
    const val MAX_BIO = 80
    const val EXTRA_INVITE = "social_invite"

    private val HANDLE_RE = Regex("^[a-z0-9_]{3,20}$")

    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private const val K_PENDING = "pending_invite"
    private var prefs: SharedPreferences? = null

    private val _handle = MutableStateFlow("")
    val handle: StateFlow<String> = _handle.asStateFlow()
    private val _bio = MutableStateFlow("")
    val bio: StateFlow<String> = _bio.asStateFlow()
    private val _avatar = MutableStateFlow("")
    val avatar: StateFlow<String> = _avatar.asStateFlow()

    /** Undangan yang menunggu keputusan pengguna (ditampilkan MainActivity sebagai dialog). */
    private val _pendingInvite = MutableStateFlow<Invite?>(null)
    val pendingInvite: StateFlow<Invite?> = _pendingInvite.asStateFlow()

    @Volatile private var serverOffset = 0L
    private var listening = false
    private var inviteListener: ChildEventListener? = null
    private var offsetListener: ValueEventListener? = null
    private var listeningFor = ""

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        appContext = context.applicationContext
        val p = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        RiderProfile.init(appContext)
        val saved = p.getString(K_HANDLE, null)
        _handle.value = saved ?: defaultHandle().also { p.edit().putString(K_HANDLE, it).putBoolean(K_CLAIMED, false).apply() }
        _bio.value = p.getString(K_BIO, "").orEmpty()
        _avatar.value = p.getString(K_AVATAR, "").orEmpty()
        restorePending(p)
    }

    private fun savePending(inv: Invite?) {
        val e = prefs?.edit() ?: return
        if (inv == null) e.remove(K_PENDING) else e.putString(
            K_PENDING,
            JSONObject().put("k", inv.key).put("f", inv.fromId).put("n", inv.fromName).put("r", inv.room)
                .put("t", inv.at).put("rcv", System.currentTimeMillis()).toString()
        )
        e.apply()
    }

    /** Undangan yang belum dijawab bertahan walau proses mati: dialog muncul lagi saat aplikasi dibuka (maks 15 menit). */
    private fun restorePending(p: SharedPreferences) {
        val raw = p.getString(K_PENDING, null) ?: return
        try {
            val j = JSONObject(raw)
            if (System.currentTimeMillis() - j.getLong("rcv") > INVITE_TTL_MS) { p.edit().remove(K_PENDING).apply(); return }
            _pendingInvite.value = Invite(j.getString("k"), j.getString("f"), j.getString("n"), j.getString("r"), j.getLong("t"))
        } catch (e: Exception) {
            p.edit().remove(K_PENDING).apply()
        }
    }

    /** ID unik bawaan: `tur_` + 6 karakter pertama riderId. */
    fun defaultHandle(): String = "tur_" + RiderProfile.riderId.lowercase().filter { it.isLetterOrDigit() }.take(6)

    fun normalizeHandle(raw: String): String = raw.trim().removePrefix("@").lowercase()
    fun isValidHandle(h: String) = HANDLE_RE.matches(h)

    // ---------- profil sendiri ----------

    /** Pulihkan ID/bio/foto dari cadangan; ID akan diklaim ulang otomatis (uid pemilik sama). */
    fun restoreProfile(handle: String, bio: String, avatarB64: String) {
        prefs?.edit()
            ?.putString(K_HANDLE, handle)?.putBoolean(K_CLAIMED, false)
            ?.putString(K_BIO, bio.take(MAX_BIO))?.putString(K_AVATAR, avatarB64)?.commit()
    }

    /** Setelah riderId diganti baru: ID teman kembali ke bawaan dan belum diklaim. */
    fun resetHandleForNewId() {
        prefs?.edit()?.remove(K_HANDLE)?.putBoolean(K_CLAIMED, false)?.commit()
    }

    fun saveBioAvatar(bio: String, avatarB64: String) {
        val b = bio.filter { !it.isISOControl() }.trim().take(MAX_BIO)
        prefs?.edit()?.putString(K_BIO, b)?.putString(K_AVATAR, avatarB64)?.apply()
        _bio.value = b
        _avatar.value = avatarB64
    }

    /** Tulis ulang profil publik + pastikan ID sudah diklaim. Aman dipanggil berulang. */
    fun publishMyProfile() {
        if (FirebaseChat.database() == null || RiderProfile.riderId.isBlank()) return
        scope.launch {
            val uid = FirebaseChat.ensureAuth() ?: return@launch
            val h = _handle.value
            val claimed = prefs?.getBoolean(K_CLAIMED, false) == true
            if (!claimed && h.isNotEmpty()) {
                var ok = claimSuspend(h, uid)
                if (!ok && isDefault(h)) { // bentrok sangat jarang: pakai varian lebih panjang
                    val alt = "tur_" + RiderProfile.riderId.lowercase().filter { it.isLetterOrDigit() }
                    if (claimSuspend(alt, uid)) {
                        prefs?.edit()?.putString(K_HANDLE, alt)?.apply()
                        _handle.value = alt
                        ok = true
                    }
                }
                if (ok) prefs?.edit()?.putBoolean(K_CLAIMED, true)?.apply()
            }
            writeProfile(uid)
        }
    }

    private fun isDefault(h: String) = h == defaultHandle()

    /** @return true setelah server mengonfirmasi (atau false bila ditolak / timeout). */
    private suspend fun writeProfile(uid: String): Boolean {
        val db = FirebaseChat.database() ?: return false
        val ref = db.getReference(PROFILES).child(RiderProfile.riderId)
        val data = mapOf(
            "u" to uid, "h" to _handle.value, "n" to RiderProfile.name.value, "c" to RiderProfile.color.value,
            "b" to _bio.value, "a" to _avatar.value, "t" to ServerValue.TIMESTAMP
        )
        return withTimeoutOrNull(TIMEOUT_MS) {
            suspendCancellableCoroutine<Boolean> { c ->
                ref.setValue(data).addOnCompleteListener { t ->
                    if (!t.isSuccessful) Log.w(TAG, "tulis profil: ${t.exception?.message}")
                    if (c.isActive) c.resume(t.isSuccessful)
                }
            }
        } ?: false
    }

    /** Ganti ID teman. [HandleResult.OK] jika berhasil diklaim; ID lama dilepas. */
    suspend fun changeHandle(raw: String): HandleResult {
        val h = normalizeHandle(raw)
        if (!isValidHandle(h)) return HandleResult.INVALID
        val old = _handle.value
        if (h == old && prefs?.getBoolean(K_CLAIMED, false) == true) return HandleResult.OK
        if (FirebaseChat.database() == null) return HandleResult.OFFLINE
        val uid = FirebaseChat.ensureAuth() ?: return HandleResult.AUTH_FAILED
        val res = withTimeoutOrNull(TIMEOUT_MS) { claimSuspend(h, uid) } ?: return HandleResult.OFFLINE
        if (!res) return HandleResult.TAKEN
        prefs?.edit()?.putString(K_HANDLE, h)?.putBoolean(K_CLAIMED, true)?.apply()
        _handle.value = h
        if (old != h && old.isNotEmpty()) release(old, uid)
        writeProfile(uid)
        return HandleResult.OK
    }

    suspend fun resetToDefaultHandle(): HandleResult = changeHandle(defaultHandle())

    private suspend fun claimSuspend(h: String, uid: String): Boolean = suspendCancellableCoroutine { cont ->
        claim(h, uid) { ok -> if (cont.isActive) cont.resume(ok) }
    }

    private fun claim(h: String, uid: String, done: (Boolean) -> Unit) {
        val db = FirebaseChat.database() ?: return done(false)
        val me = RiderProfile.riderId
        db.getReference(HANDLES).child(h).runTransaction(object : Transaction.Handler {
            override fun doTransaction(d: MutableData): Transaction.Result {
                val owner = d.child("u").getValue(String::class.java)
                if (owner == null || owner == uid) {
                    d.value = mapOf("rid" to me, "u" to uid, "ts" to System.currentTimeMillis())
                    return Transaction.success(d)
                }
                return Transaction.abort()
            }

            override fun onComplete(error: DatabaseError?, committed: Boolean, snapshot: DataSnapshot?) {
                if (error != null) Log.w(TAG, "claim $h: ${error.message}")
                done(committed && error == null)
            }
        }, false)
    }

    private fun release(h: String, uid: String) {
        val db = FirebaseChat.database() ?: return
        db.getReference(HANDLES).child(h).runTransaction(object : Transaction.Handler {
            override fun doTransaction(d: MutableData): Transaction.Result {
                if (d.child("u").getValue(String::class.java) == uid) { d.value = null; return Transaction.success(d) }
                return Transaction.abort()
            }

            override fun onComplete(error: DatabaseError?, committed: Boolean, snapshot: DataSnapshot?) = Unit
        }, false)
    }

    // ---------- cari / baca profil ----------

    /** @return profil, atau null jika ID tidak ada. Melempar [java.io.IOException] bila jaringan/Firebase tidak tersedia. */
    suspend fun lookup(raw: String): PublicProfile? {
        val h = normalizeHandle(raw)
        if (!isValidHandle(h)) return null
        val db = FirebaseChat.database() ?: throw java.io.IOException("Firebase belum siap")
        FirebaseChat.ensureAuth() ?: throw java.io.IOException("auth")
        val rid = withTimeoutOrNull(TIMEOUT_MS) { readString(db.getReference(HANDLES).child(h).child("rid")) }
            ?: throw java.io.IOException("timeout")
        if (rid.isEmpty()) return null
        return fetchProfile(rid) ?: PublicProfile(rid, h, "Rider", RadarPalette.forId(rid), "", "")
    }

    suspend fun fetchProfile(riderId: String): PublicProfile? {
        val db = FirebaseChat.database() ?: return null
        FirebaseChat.ensureAuth() ?: return null
        val snap = withTimeoutOrNull(TIMEOUT_MS) { readSnap(db.getReference(PROFILES).child(riderId)) } ?: return null
        if (!snap.exists()) return null
        return PublicProfile(
            riderId = riderId,
            handle = snap.child("h").getValue(String::class.java).orEmpty(),
            name = snap.child("n").getValue(String::class.java).orEmpty().ifBlank { "Rider" },
            color = (snap.child("c").getValue(Long::class.java) ?: 0L).toInt().takeIf { it != 0 } ?: RadarPalette.forId(riderId),
            bio = snap.child("b").getValue(String::class.java).orEmpty().take(MAX_BIO),
            avatar = snap.child("a").getValue(String::class.java).orEmpty().take(40_000)
        )
    }

    private suspend fun readSnap(ref: com.google.firebase.database.DatabaseReference): DataSnapshot? =
        suspendCancellableCoroutine { cont: CancellableContinuation<DataSnapshot?> ->
            ref.get().addOnCompleteListener { t ->
                if (cont.isActive) cont.resume(if (t.isSuccessful) t.result else null)
            }
        }

    private suspend fun readString(ref: com.google.firebase.database.DatabaseReference): String? {
        val snap = readSnap(ref) ?: return null
        return snap.getValue(String::class.java).orEmpty()
    }

    // ---------- tambah teman & undangan ----------

    /** Simpan sebagai teman di perangkat ini, lalu kabari pihak lain agar otomatis menambahkan balik. */
    fun addFriend(p: PublicProfile) {
        FriendRepository.onPaired(p.riderId, p.name, p.color, explicit = true)
        com.turing.rider.account.AccountManager.markDirty()
        push(p.riderId, "friend", "")
    }

    /**
     * Undang [toId] masuk ke ruang interkom internet kita. Hasil dikirim ke [done] di MAIN thread.
     * Undangan memakai mode Internet; bila interkom offline sedang aktif, hasilnya [InviteResult.NEED_INTERNET_MODE].
     */
    fun sendInvite(toId: String, done: (InviteResult) -> Unit) {
        val room = RiderProfile.room.value
        val st = IntercomStateHolder.state.value
        if (st.status != IntercomStatus.OFF && st.transport != IntercomTransport.INTERNET) {
            done(InviteResult.NEED_INTERNET_MODE); return
        }
        if (room.isBlank() || FirebaseChat.database() == null) { done(InviteResult.FAILED); return }
        if (!RiderProfile.internetIntercom.value && st.status == IntercomStatus.OFF) {
            RiderProfile.setInternetIntercom(true)
            IntercomStateHolder.setTransport(IntercomTransport.INTERNET)
        }
        push(toId, "invite", room) { ok -> done(if (ok) InviteResult.SENT else InviteResult.FAILED) }
    }

    private fun push(toId: String, kind: String, room: String, done: ((Boolean) -> Unit)? = null) {
        val db = FirebaseChat.database()
        if (db == null) { done?.invoke(false); return }
        scope.launch {
            // Callback selalu di main thread (pemanggil menampilkan Toast/UI)
            suspend fun finish(ok: Boolean) { withContext(Dispatchers.Main) { done?.invoke(ok) } }
            val uid = FirebaseChat.ensureAuth()
            if (uid == null) { finish(false); return@launch }
            // Rules memeriksa bahwa pengirim (f) = pemilik profil: pastikan profil kita sudah ada di server
            if (!writeProfile(uid)) { finish(false); return@launch }
            val ref = db.getReference(INVITES).child(toId).push()
            val data = mapOf(
                "k" to kind, "f" to RiderProfile.riderId, "n" to RiderProfile.name.value,
                "room" to room, "t" to ServerValue.TIMESTAMP
            )
            val ok = withTimeoutOrNull(TIMEOUT_MS) {
                suspendCancellableCoroutine<Boolean> { c ->
                    ref.setValue(data).addOnCompleteListener { t -> if (c.isActive) c.resume(t.isSuccessful) }
                }
            } ?: false
            if (ok && kind == "invite") com.turing.rider.push.PushClient.notifyInvite(toId, room)
            finish(ok)
        }
    }

    /**
     * Mulai mendengarkan undangan (idempoten). Dipanggil dari MainActivity dan AlertService.
     * Urutan: login anonim -> profil (berisi uid pemilik) tertulis -> baru pasang listener, karena Rules
     * hanya mengizinkan membaca `invites/<kita>` bagi pemilik profil.
     */
    @Synchronized
    fun startListening() {
        if (FirebaseChat.database() == null) return
        val me = RiderProfile.riderId
        if (me.isBlank()) return
        if (listening && listeningFor == me) return
        listening = true
        listeningFor = me
        scope.launch {
            val uid = FirebaseChat.ensureAuth()
            val db = FirebaseChat.database()
            if (uid == null || db == null || !writeProfile(uid)) {
                synchronized(this@SocialDirectory) { listening = false } // dicoba lagi saat aplikasi dibuka / layanan siaga hidup
                return@launch
            }
            // klaim ID bawaan bila belum
            if (prefs?.getBoolean(K_CLAIMED, false) != true) publishMyProfile()

            val off = object : ValueEventListener {
                override fun onDataChange(s: DataSnapshot) { serverOffset = s.getValue(Long::class.java) ?: 0L }
                override fun onCancelled(e: DatabaseError) = Unit
            }
            db.getReference(".info/serverTimeOffset").addValueEventListener(off)
            offsetListener = off

            val l = object : ChildEventListener {
                override fun onChildAdded(s: DataSnapshot, prev: String?) {
                    handleIncoming(s)
                    s.ref.removeValue()
                }
                override fun onChildChanged(s: DataSnapshot, prev: String?) = Unit
                override fun onChildRemoved(s: DataSnapshot) = Unit
                override fun onChildMoved(s: DataSnapshot, prev: String?) = Unit
                override fun onCancelled(e: DatabaseError) {
                    Log.w(TAG, "invites dibatalkan: ${e.message}")
                    synchronized(this@SocialDirectory) { listening = false }
                }
            }
            db.getReference(INVITES).child(me).addChildEventListener(l)
            inviteListener = l
        }
    }

    private fun handleIncoming(s: DataSnapshot) {
        val kind = s.child("k").getValue(String::class.java).orEmpty()
        val from = s.child("f").getValue(String::class.java).orEmpty()
        val name = s.child("n").getValue(String::class.java).orEmpty().ifBlank { "Rider" }.take(40)
        val room = s.child("room").getValue(String::class.java).orEmpty()
        val t = s.child("t").getValue(Long::class.java) ?: 0L
        if (from.isBlank() || from == RiderProfile.riderId) return
        val age = System.currentTimeMillis() + serverOffset - t
        when (kind) {
            "friend" -> {
                FriendRepository.onPaired(from, name)
                notify(from.hashCode() and 0xFFFF, appContext.getString(R.string.social_notif_friend_title),
                    appContext.getString(R.string.social_notif_friend_text, name), null)
            }
            "invite" -> {
                if (t > 0 && age > INVITE_TTL_MS) return
                if (room.length !in 6..20) return
                FriendRepository.onPaired(from, name)
                val inv = Invite(s.key.orEmpty(), from, name, room, t)
                _pendingInvite.value = inv
                savePending(inv)
                notify(NOTIF_BASE + (from.hashCode() and 0xFFFF), appContext.getString(R.string.social_notif_invite_title),
                    appContext.getString(R.string.social_notif_invite_text, name), inv)
            }
        }
    }

    /** Notifikasi undangan dari push FCM (aplikasi tertutup). Undangan sendiri tetap dibaca dari Firebase saat aplikasi dibuka. */
    fun showPushInvite(ctx: Context, fromId: String, name: String, room: String) {
        init(ctx)
        notify(NOTIF_BASE + (fromId.hashCode() and 0xFFFF), appContext.getString(R.string.social_notif_invite_title),
            appContext.getString(R.string.social_notif_invite_text, name),
            Invite("", fromId, name, room, System.currentTimeMillis()))
    }

    private fun notify(id: Int, title: String, text: String, inv: Invite?) {
        try {
            val ctx = appContext
            ChatNotifier.ensureChannel(ctx)
            val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (inv != null) open.putExtra(EXTRA_INVITE, true)
            val pi = PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val n = NotificationCompat.Builder(ctx, ChatNotifier.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_intercom)
                .setContentTitle(title).setContentText(text)
                .setAutoCancel(true).setContentIntent(pi)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_SOCIAL)
                .build()
            NotificationManagerCompat.from(ctx).notify(id, n)
        } catch (_: SecurityException) {
            // izin notifikasi belum diberikan
        }
    }

    fun dismissInvite() { _pendingInvite.value = null; savePending(null) }

    /** Terima undangan: pindah ke ruang pengundang dan nyalakan/arahkan interkom internet. */
    fun acceptInvite(ctx: Context, inv: Invite) {
        _pendingInvite.value = null
        savePending(null)
        NotificationManagerCompat.from(ctx).cancel(NOTIF_BASE + (inv.fromId.hashCode() and 0xFFFF))
        if (!RiderProfile.setRoom(inv.room)) return
        RiderProfile.setInternetIntercom(true)
        val st = IntercomStateHolder.state.value
        when {
            st.status == IntercomStatus.OFF -> {
                IntercomStateHolder.setTransport(IntercomTransport.INTERNET)
                if (PermissionHelper.intercomMissing(ctx).isEmpty()) IntercomService.start(ctx)
                else Toast.makeText(ctx, R.string.social_invite_need_perm, Toast.LENGTH_LONG).show()
            }
            st.status == IntercomStatus.ACTIVE && st.transport == IntercomTransport.INTERNET -> IntercomService.retryNet(ctx)
            else -> Toast.makeText(ctx, R.string.social_invite_busy, Toast.LENGTH_LONG).show()
        }
    }
}
