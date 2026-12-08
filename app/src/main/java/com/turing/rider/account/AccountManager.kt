package com.turing.rider.account

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.gms.tasks.Task
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.database.ServerValue
import com.turing.rider.data.FriendEntity
import com.turing.rider.data.MotorcycleEntity
import com.turing.rider.data.TripEntity
import com.turing.rider.data.TuringDatabase
import com.turing.rider.radar.RiderProfile
import com.turing.rider.service.AlertService
import com.turing.rider.social.FirebaseChat
import com.turing.rider.social.SocialDirectory
import com.turing.rider.util.AppShutdown
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class SignInResult {
    /** Akun baru ditautkan ke identitas yang sudah ada (progress lokal ikut). */
    LINKED,
    /** Masuk ke akun yang sudah ada (mis. HP baru): tawarkan pemulihan cadangan. */
    SWITCHED,
    CANCELLED, NOT_CONFIGURED, NO_NETWORK, NO_GOOGLE_ACCOUNT, WRONG_PASSWORD, WEAK_PASSWORD, INVALID_EMAIL, PROVIDER_DISABLED, FAILED
}

/** [signedIn] = akun Google/Email (bukan tamu). */
data class AccountState(val signedIn: Boolean = false, val provider: String = "", val label: String = "", val lastBackup: Long = 0L)

data class BackupMeta(val ts: Long, val trips: Int, val friends: Int, val bikes: Int)

/**
 * Akun & cadangan progress. Tamu = login anonim Firebase (tanpa cadangan cloud; data hanya di HP ini).
 * Google/Email ditautkan ke identitas anonim yang sama (uid tetap), jadi ID teman dan profil publik ikut aman.
 * Cadangan: `users/<uid>/backup` = {v, ts, trips, friends, bikes, data(gzip+base64 JSON)}; Rules hanya mengizinkan
 * pemilik non-anonim.
 */
object AccountManager {
    private const val TAG = "AccountManager"
    private const val PREFS = "myturing_account"
    private const val K_GATE = "gate_seen"
    private const val K_AUTO = "auto_backup"
    private const val K_LAST = "last_backup"
    private const val MAX_TRIPS = 2000
    private const val TIMEOUT_MS = 20_000L
    private const val DEBOUNCE_MS = 30_000L
    private const val DUE_MS = 6 * 3_600_000L

    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(AccountState())
    val state: StateFlow<AccountState> = _state.asStateFlow()

    @Volatile private var dirty = false
    private var debounce: Job? = null

    private fun prefs() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun init(ctx: Context) {
        if (!::appContext.isInitialized) appContext = ctx.applicationContext
        refresh()
    }

    fun gateSeen(): Boolean = prefs().getBoolean(K_GATE, false)
    fun markGateSeen() = prefs().edit().putBoolean(K_GATE, true).apply()
    fun autoBackup(): Boolean = prefs().getBoolean(K_AUTO, true)
    fun setAutoBackup(on: Boolean) = prefs().edit().putBoolean(K_AUTO, on).apply()

    /** Hitung ulang status dari FirebaseAuth. */
    fun refresh() {
        val u = FirebaseChat.auth()?.currentUser
        _state.value = if (u == null || u.isAnonymous) {
            AccountState(false, "", "", prefs().getLong(K_LAST, 0L))
        } else {
            val google = u.providerData.any { it.providerId == "google.com" }
            AccountState(
                true, if (google) "Google" else "Email",
                u.email ?: u.displayName.orEmpty(), prefs().getLong(K_LAST, 0L)
            )
        }
    }

    private fun signedUid(): String? = FirebaseChat.auth()?.currentUser?.takeIf { !it.isAnonymous }?.uid

    // ---------------------------------------------------------------- login

    /** Pesan teknis terakhir (kode error) agar penyebab login gagal bisa dilihat di layar. */
    @Volatile var lastError: String = ""

    private suspend fun googleToken(activity: Activity, option: androidx.credentials.CredentialOption): String? {
        val req = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val cred = CredentialManager.create(activity).getCredential(activity, req).credential
        return if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
            GoogleIdTokenCredential.createFrom(cred.data).idToken else null
    }

    suspend fun signInWithGoogle(activity: Activity): SignInResult {
        val webId = AccountConfig.GOOGLE_WEB_CLIENT_ID
        lastError = ""
        if (webId.isBlank()) return SignInResult.NOT_CONFIGURED
        if (FirebaseChat.ensureAuth() == null) return SignInResult.NO_NETWORK
        var token: String? = null
        try {
            // Percobaan 1: bottom sheet pilih akun
            token = googleToken(activity, GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(false)
                .setServerClientId(webId)
                .setAutoSelectEnabled(false)
                .build())
        } catch (e: GetCredentialCancellationException) {
            return SignInResult.CANCELLED
        } catch (e: androidx.credentials.exceptions.NoCredentialException) {
            lastError = "NoCredential(1): ${e.message}"
            Log.w(TAG, lastError)
        } catch (e: GetCredentialException) {
            lastError = "${e.type}: ${e.message}"
            Log.w(TAG, "Google(1): $lastError")
        } catch (e: Exception) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            Log.w(TAG, "Google(1): $lastError")
        }
        if (token == null) {
            // Percobaan 2: alur "Sign in with Google" (tombol), lebih toleran
            try {
                token = googleToken(activity, GetSignInWithGoogleOption.Builder(webId).build())
            } catch (e: GetCredentialCancellationException) {
                return SignInResult.CANCELLED
            } catch (e: androidx.credentials.exceptions.NoCredentialException) {
                lastError += " | NoCredential(2): ${e.message}"
                return SignInResult.NO_GOOGLE_ACCOUNT
            } catch (e: GetCredentialException) {
                lastError += " | ${e.type}: ${e.message}"
                Log.w(TAG, "Google(2): $lastError")
                return SignInResult.FAILED
            } catch (e: Exception) {
                lastError += " | ${e.javaClass.simpleName}: ${e.message}"
                return SignInResult.FAILED
            }
        }
        if (token == null) return SignInResult.FAILED
        return complete(GoogleAuthProvider.getCredential(token, null), null)
    }

    /** Email + kata sandi: akun dibuat bila belum ada, masuk bila sudah ada. */
    suspend fun signInWithEmail(email: String, password: String): SignInResult {
        lastError = ""
        if (FirebaseChat.ensureAuth() == null) { lastError = "anonymous auth gagal (cek Anonymous diaktifkan & internet)"; return SignInResult.NO_NETWORK }
        return complete(EmailAuthProvider.getCredential(email.trim(), password), email.trim() to password)
    }

    private suspend fun complete(cred: AuthCredential, emailPass: Pair<String, String>?): SignInResult {
        val auth = FirebaseChat.auth() ?: return SignInResult.NO_NETWORK
        val user = auth.currentUser
        try {
            if (user != null && user.isAnonymous) {
                try {
                    withTimeoutOrNull(TIMEOUT_MS) { user.linkWithCredential(cred).await() } ?: return SignInResult.NO_NETWORK
                    refresh()
                    return SignInResult.LINKED
                } catch (e: FirebaseAuthUserCollisionException) {
                    // akun sudah ada: lanjut masuk ke akun itu
                }
            }
            withTimeoutOrNull(TIMEOUT_MS) {
                if (emailPass != null) auth.signInWithEmailAndPassword(emailPass.first, emailPass.second).await()
                else auth.signInWithCredential(cred).await()
            } ?: return SignInResult.NO_NETWORK
            refresh()
            return SignInResult.SWITCHED
        } catch (e: FirebaseAuthWeakPasswordException) {
            return SignInResult.WEAK_PASSWORD
        } catch (e: FirebaseAuthInvalidCredentialsException) {
            val bad = e.errorCode == "ERROR_INVALID_EMAIL" || e.errorCode == "ERROR_MALFORMED_EMAIL"
            return if (bad) SignInResult.INVALID_EMAIL else SignInResult.WRONG_PASSWORD
        } catch (e: FirebaseNetworkException) {
            lastError = "network"
            return SignInResult.NO_NETWORK
        } catch (e: FirebaseAuthException) {
            lastError = e.errorCode
            Log.w(TAG, "login: ${e.errorCode} ${e.message}")
            return if (e.errorCode == "ERROR_OPERATION_NOT_ALLOWED") SignInResult.PROVIDER_DISABLED else SignInResult.FAILED
        } catch (e: Exception) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            Log.w(TAG, "login: ${e.message}")
            return SignInResult.FAILED
        }
    }

    // ---------------------------------------------------------------- cadangan

    fun markDirty() {
        dirty = true
        scheduleBackup()
    }

    private fun scheduleBackup() {
        if (!::appContext.isInitialized || signedUid() == null || !autoBackup()) return
        debounce?.cancel()
        debounce = scope.launch {
            delay(DEBOUNCE_MS)
            backup()
        }
    }

    /** Dipanggil saat aplikasi ke latar: cadangkan bila ada perubahan atau sudah lama. */
    fun backupIfDue() {
        if (!::appContext.isInitialized || signedUid() == null || !autoBackup()) return
        val last = prefs().getLong(K_LAST, 0L)
        if (dirty || System.currentTimeMillis() - last > DUE_MS) scope.launch { backup() }
    }

    suspend fun backup(): Boolean = withContext(Dispatchers.IO) {
        val uid = signedUid() ?: return@withContext false
        val db = FirebaseChat.database() ?: return@withContext false
        try {
            val dbRoom = TuringDatabase.get(appContext)
            val trips = dbRoom.tripDao().recent(MAX_TRIPS)
            val friends = dbRoom.friendDao().all()
            val bikes = dbRoom.maintenanceDao().list()
            val json = JSONObject()
                .put("rid", RiderProfile.riderId)
                .put("name", RiderProfile.name.value)
                .put("color", RiderProfile.color.value)
                .put("room", RiderProfile.room.value)
                .put("handle", SocialDirectory.handle.value)
                .put("bio", SocialDirectory.bio.value)
                .put("avatar", SocialDirectory.avatar.value)
                .put("trips", JSONArray().also { a ->
                    trips.forEach { a.put(JSONArray().put(it.id).put(it.endTime).put(it.distanceM.toDouble()).put(it.maxSpeedKmh).put(it.durationMs).put(it.track).put(it.dest)) }
                })
                .put("friends", JSONArray().also { a ->
                    friends.forEach { a.put(JSONArray().put(it.riderId).put(it.callsign).put(it.color).put(it.lastConnectedTime).put(it.lastSeen).put(it.tripCount)) }
                })
                .put("bikes", JSONArray().also { a ->
                    bikes.forEach {
                        a.put(
                            JSONObject().put("brand", it.brand).put("model", it.model).put("year", it.year).put("plate", it.plate)
                                .put("odo", it.odometerKm).put("oil", it.lastOilChangeKm).put("air", it.lastAirFilterKm)
                                .put("oilInt", it.oilIntervalKm).put("airInt", it.airFilterIntervalKm).put("created", it.createdAt)
                        )
                    }
                })
            val data = gzip(json.toString())
            val ref = db.getReference("users").child(uid).child("backup")
            val ok = withTimeoutOrNull(TIMEOUT_MS) {
                ref.setValue(
                    mapOf(
                        "v" to 1, "ts" to ServerValue.TIMESTAMP, "trips" to trips.size, "friends" to friends.size,
                        "bikes" to bikes.size, "data" to data
                    )
                ).await()
                true
            } ?: false
            if (ok) {
                dirty = false
                prefs().edit().putLong(K_LAST, System.currentTimeMillis()).apply()
                refresh()
            }
            ok
        } catch (e: Exception) {
            Log.w(TAG, "backup gagal: ${e.message}")
            false
        }
    }

    /** Info cadangan di cloud (tanpa mengunduh isinya). Null bila belum ada / gagal. */
    suspend fun peek(): BackupMeta? = withContext(Dispatchers.IO) {
        val uid = signedUid() ?: return@withContext null
        val db = FirebaseChat.database() ?: return@withContext null
        try {
            val snap = withTimeoutOrNull(TIMEOUT_MS) { db.getReference("users").child(uid).child("backup").get().await() }
            if (snap == null || !snap.exists()) return@withContext null
            BackupMeta(
                snap.child("ts").getValue(Long::class.java) ?: 0L,
                snap.child("trips").getValue(Int::class.java) ?: 0,
                snap.child("friends").getValue(Int::class.java) ?: 0,
                snap.child("bikes").getValue(Int::class.java) ?: 0
            )
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Pulihkan: perjalanan dan teman digabung (union), motor ditambahkan bila belum ada, identitas dan profil diambil
     * dari cadangan. Setelah true, aplikasi HARUS dimulai ulang ([restartApp]).
     */
    suspend fun restore(): Boolean = withContext(Dispatchers.IO) {
        val uid = signedUid() ?: return@withContext false
        val db = FirebaseChat.database() ?: return@withContext false
        try {
            val snap = withTimeoutOrNull(TIMEOUT_MS) { db.getReference("users").child(uid).child("backup").child("data").get().await() }
            val raw = snap?.getValue(String::class.java) ?: return@withContext false
            val j = JSONObject(gunzip(raw))
            val room = TuringDatabase.get(appContext)

            val trips = j.optJSONArray("trips") ?: JSONArray()
            for (i in 0 until trips.length()) {
                val a = trips.getJSONArray(i)
                room.tripDao().upsert(TripEntity(a.getLong(0), a.getLong(1), a.getDouble(2).toFloat(), a.getInt(3), a.getLong(4), a.optString(5, ""), a.optString(6, "")))
            }
            val friends = j.optJSONArray("friends") ?: JSONArray()
            for (i in 0 until friends.length()) {
                val a = friends.getJSONArray(i)
                room.friendDao().upsert(FriendEntity(a.getString(0), a.getString(1), a.getInt(2), a.getLong(3), a.getLong(4), a.getInt(5)))
            }
            val have = room.maintenanceDao().list().map { it.plate + "|" + it.createdAt }.toHashSet()
            val bikes = j.optJSONArray("bikes") ?: JSONArray()
            for (i in 0 until bikes.length()) {
                val o = bikes.getJSONObject(i)
                val key = o.getString("plate") + "|" + o.getLong("created")
                if (key in have) continue
                room.maintenanceDao().insert(
                    MotorcycleEntity(
                        brand = o.getString("brand"), model = o.getString("model"), year = o.getInt("year"), plate = o.getString("plate"),
                        odometerKm = o.getInt("odo"), lastOilChangeKm = o.getInt("oil"), lastAirFilterKm = o.getInt("air"),
                        oilIntervalKm = o.optInt("oilInt", MotorcycleEntity.DEFAULT_OIL_INTERVAL_KM),
                        airFilterIntervalKm = o.optInt("airInt", MotorcycleEntity.DEFAULT_AIR_FILTER_INTERVAL_KM),
                        createdAt = o.getLong("created")
                    )
                )
            }
            RiderProfile.restoreIdentity(j.optString("rid"), j.optString("name"), j.optInt("color"), j.optString("room"))
            SocialDirectory.restoreProfile(j.optString("handle").ifBlank { SocialDirectory.defaultHandle() }, j.optString("bio"), j.optString("avatar"))
            true
        } catch (e: Exception) {
            Log.w(TAG, "restore gagal: ${e.message}")
            false
        }
    }

    /** Akun cloud berganti tanpa cadangan lama: pakai identitas baru supaya profil publik bisa ditulis oleh uid baru. */
    fun adoptNewIdentity() {
        RiderProfile.regenerateId()
        SocialDirectory.resetHandleForNewId()
    }

    // ---------------------------------------------------------------- keluar

    /** Cadangkan lalu hapus data lokal dan keluar. Data tetap aman di cloud; masuk lagi untuk memulihkan. */
    suspend fun signOutAndWipe(): Boolean {
        if (signedUid() != null && !backup()) return false // jangan hapus kalau cadangan terakhir gagal
        withContext(Dispatchers.IO) {
            TuringDatabase.get(appContext).clearAllTables()
            listOf("myturing_radar", "myturing_social", "myturing_avatars", "myturing_removed_friends", PREFS).forEach {
                appContext.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
            }
        }
        FirebaseChat.auth()?.signOut()
        return true
    }

    /** Mulai ulang aplikasi bersih (identitas berubah). */
    fun restartApp(ctx: Context) {
        val app = ctx.applicationContext
        try { AlertService.stop(app) } catch (_: Exception) { }
        try { AppShutdown.stopAll(app) } catch (_: Exception) { }
        val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK) ?: return
        Handler(Looper.getMainLooper()).postDelayed({
            app.startActivity(launch)
            Handler(Looper.getMainLooper()).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 400)
        }, 300)
    }

    // ---------------------------------------------------------------- util

    private fun gzip(s: String): String {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(s.toByteArray(Charsets.UTF_8)) }
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    private fun gunzip(b64: String): String =
        GZIPInputStream(ByteArrayInputStream(Base64.decode(b64, Base64.DEFAULT))).use { it.readBytes().toString(Charsets.UTF_8) }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { c ->
        addOnCompleteListener { t ->
            if (!c.isActive) return@addOnCompleteListener
            if (t.isSuccessful) c.resume(t.result) else c.resumeWithException(t.exception ?: Exception("task gagal"))
        }
    }
}
