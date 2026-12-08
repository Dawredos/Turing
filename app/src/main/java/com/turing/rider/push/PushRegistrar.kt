package com.turing.rider.push

import android.content.Context
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.firebase.messaging.FirebaseMessaging
import com.turing.rider.radar.RiderProfile
import com.turing.rider.social.FirebaseChat
import com.turing.rider.util.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import com.google.firebase.database.ServerValue
import kotlin.coroutines.resume

/** Mendaftarkan token FCM perangkat ini ke `fcm/<riderId>` (tidak bisa dibaca klien; hanya Worker yang membacanya). */
object PushRegistrar {
    private const val TAG = "PushRegistrar"
    private const val PREFS = "myturing_push"
    private const val REFRESH_MS = 7L * 24 * 3600 * 1000
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun messaging(): FirebaseMessaging? = try {
        FirebaseChat.database()?.app?.get(FirebaseMessaging::class.java)
    } catch (e: Exception) {
        Log.w(TAG, "FCM tidak tersedia: ${e.message}")
        null
    }

    /** Daftarkan token bila push diaktifkan; hapus bila dimatikan. Aman dipanggil berulang. */
    fun sync(ctx: Context) {
        val app = ctx.applicationContext
        scope.launch {
            if (!PushConfig.ready) return@launch
            if (AppSettings.liveAlerts(app)) register(app, null, force = false) else unregister(app)
        }
    }

    /** Dipanggil PushService saat Google memberi token baru. */
    fun onNewToken(ctx: Context, token: String) {
        val app = ctx.applicationContext
        scope.launch {
            if (PushConfig.ready && AppSettings.liveAlerts(app)) register(app, token, force = true)
        }
    }

    private suspend fun register(ctx: Context, known: String?, force: Boolean) {
        val db = FirebaseChat.database() ?: return
        val uid = FirebaseChat.ensureAuth() ?: return
        val token = known ?: (messaging()?.token?.await() ?: return)
        val rid = RiderProfile.riderId
        if (rid.isBlank()) return
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val sig = "$token|$rid|$uid"
        if (!force && p.getString("sig", "") == sig && System.currentTimeMillis() - p.getLong("at", 0) < REFRESH_MS) return
        val ok = withTimeoutOrNull(15_000L) {
            suspendCancellableCoroutine<Boolean> { c ->
                db.getReference("fcm").child(rid)
                    .setValue(mapOf("t" to token, "u" to uid, "ts" to ServerValue.TIMESTAMP))
                    .addOnCompleteListener { t ->
                        if (!t.isSuccessful) Log.w(TAG, "tulis token: ${t.exception?.message}")
                        if (c.isActive) c.resume(t.isSuccessful)
                    }
            }
        } ?: false
        if (ok) p.edit().putString("sig", sig).putLong("at", System.currentTimeMillis()).apply()
    }

    private suspend fun unregister(ctx: Context) {
        val db = FirebaseChat.database() ?: return
        if (FirebaseChat.ensureAuth() == null) return
        val rid = RiderProfile.riderId
        if (rid.isBlank()) return
        withTimeoutOrNull(15_000L) {
            suspendCancellableCoroutine<Unit> { c ->
                db.getReference("fcm").child(rid).removeValue().addOnCompleteListener { if (c.isActive) c.resume(Unit) }
            }
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    private suspend fun <T> Task<T>.await(): T? = suspendCancellableCoroutine { c ->
        addOnCompleteListener { t -> if (c.isActive) c.resume(if (t.isSuccessful) t.result else null) }
    }
}
