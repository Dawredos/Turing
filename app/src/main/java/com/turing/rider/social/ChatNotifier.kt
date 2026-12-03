package com.turing.rider.social

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.turing.rider.MainActivity
import com.turing.rider.R
import com.turing.rider.data.ChatMessageEntity

object ChatNotifier {
    const val CHANNEL_ID = "turing_chat"
    const val EXTRA_FRIEND_ID = "chat_friend_id"
    const val EXTRA_FRIEND_NAME = "chat_friend_name"
    const val KEY_REPLY = "reply_text"
    const val ACTION_REPLY = "com.turing.rider.action.CHAT_REPLY"

    fun ensureChannel(ctx: Context) {
        val ch = NotificationChannel(
            CHANNEL_ID, ctx.getString(R.string.chat_channel_name), NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = ctx.getString(R.string.chat_channel_desc)
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 250, 150, 250)
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    fun show(ctx: Context, friendId: String, callsign: String, msgs: List<ChatMessageEntity>) {
        if (msgs.isEmpty()) return
        if (!com.turing.rider.util.AppSettings.chatNotifications(ctx)) return // dimatikan di Pengaturan
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val nid = friendId.hashCode()
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0

        val open = PendingIntent.getActivity(
            ctx, nid,
            Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(EXTRA_FRIEND_ID, friendId)
                .putExtra(EXTRA_FRIEND_NAME, callsign),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val remoteInput = RemoteInput.Builder(KEY_REPLY)
            .setLabel(ctx.getString(R.string.chat_reply_hint))
            .setChoices(ctx.resources.getStringArray(R.array.chat_quick_replies))
            .build()

        val replyPi = PendingIntent.getBroadcast(
            ctx, nid,
            Intent(ctx, ChatReplyReceiver::class.java)
                .setAction(ACTION_REPLY)
                .putExtra(EXTRA_FRIEND_ID, friendId),
            mutable or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val reply = NotificationCompat.Action.Builder(0, ctx.getString(R.string.chat_reply), replyPi)
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build()

        val me = Person.Builder().setName(ctx.getString(R.string.chat_me)).build()
        val them = Person.Builder().setName(callsign).build()
        val style = NotificationCompat.MessagingStyle(me).also { s ->
            msgs.forEach { s.addMessage(it.text, it.timestamp, them) }
        }

        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_group)
            .setContentTitle(callsign)
            .setContentText(msgs.last().text)
            .setStyle(style)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL) // Android < 8; >= 8 memakai channel
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(reply)
            .build()
        NotificationManagerCompat.from(ctx).notify(nid, n)
    }

    fun clear(ctx: Context, friendId: String) {
        NotificationManagerCompat.from(ctx).cancel(friendId.hashCode())
    }
}
