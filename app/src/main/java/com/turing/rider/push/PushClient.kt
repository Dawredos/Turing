package com.turing.rider.push

import android.util.Log
import com.google.android.gms.tasks.Task
import com.turing.rider.radar.RiderProfile
import com.turing.rider.social.FirebaseChat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

/** Meminta Worker mengirim push ke penerima. Gagal diam-diam: pesan tetap sampai lewat Firebase saat aplikasi dibuka. */
object PushClient {
    private const val TAG = "PushClient"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun notifyChat(toId: String, text: String) =
        post(JSONObject().put("kind", "chat").put("to", toId).put("text", text.take(120)))

    fun notifyInvite(toId: String, room: String) =
        post(JSONObject().put("kind", "invite").put("to", toId).put("room", room))

    fun notifyAlert(room: String, text: String) =
        post(JSONObject().put("kind", "alert").put("room", room).put("text", text.take(120)))

    private fun post(body: JSONObject) {
        if (!PushConfig.ready) return
        scope.launch {
            try {
                val user = FirebaseChat.auth()?.currentUser ?: return@launch
                val idToken = withTimeoutOrNull(10_000L) { user.getIdToken(false).await() }?.token ?: return@launch
                body.put("from", RiderProfile.riderId)
                val conn = (URL(PushConfig.WORKER_URL.trim().trimEnd('/') + "/push").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8_000
                    readTimeout = 10_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer $idToken")
                }
                try {
                    conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    if (code != 200) Log.w(TAG, "Worker HTTP $code")
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                Log.w(TAG, "push gagal: ${e.message}")
            }
        }
    }

    private suspend fun <T> Task<T>.await(): T? = suspendCancellableCoroutine { c ->
        addOnCompleteListener { t -> if (c.isActive) c.resume(if (t.isSuccessful) t.result else null) }
    }
}
