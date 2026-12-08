package com.turing.rider.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.turing.rider.data.ChatMessageEntity
import com.turing.rider.data.TuringDatabase
import com.turing.rider.radar.RiderProfile
import com.turing.rider.social.AppVisibility
import com.turing.rider.social.ChatNotifier
import com.turing.rider.social.GroupAlerts
import com.turing.rider.social.SocialDirectory
import com.turing.rider.util.AppSettings
import kotlinx.coroutines.runBlocking

/**
 * Penerima push FCM (pesan data dari Worker). Berjalan sebentar lalu proses boleh dimatikan OS lagi,
 * jadi tidak ada service permanen di latar belakang. Saat aplikasi sedang tampil, push diabaikan karena
 * listener Firebase di dalam aplikasi sudah menanganinya.
 */
class PushService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        PushRegistrar.onNewToken(applicationContext, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val d = message.data
        if (d.isEmpty() || AppVisibility.isForeground) return
        if (!AppSettings.liveAlerts(this)) return
        val from = d["f"].orEmpty()
        if (from.isBlank() || from == RiderProfile.riderId) return
        val name = d["n"].orEmpty().ifBlank { "Rider" }.take(40)
        when (d["k"]) {
            "chat" -> {
                val text = d["m"].orEmpty().take(120)
                if (text.isBlank()) return
                // Hanya dari teman (data teman ada di Room)
                val friend = runBlocking { TuringDatabase.get(applicationContext).friendDao().get(from) } ?: return
                val m = ChatMessageEntity(
                    "push_${from}_${System.currentTimeMillis()}", from, text, false,
                    System.currentTimeMillis(), ChatMessageEntity.STATUS_RECEIVED, false
                )
                ChatNotifier.show(applicationContext, from, friend.callsign.ifBlank { name }, listOf(m))
            }
            "invite" -> {
                val room = d["room"].orEmpty()
                if (room.length in 6..20) SocialDirectory.showPushInvite(applicationContext, from, name, room)
            }
            "alert" -> {
                val text = d["m"].orEmpty().take(120)
                if (text.isNotBlank() && AppSettings.rainAlerts(this)) GroupAlerts.showPush(applicationContext, name, text)
            }
        }
    }
}
