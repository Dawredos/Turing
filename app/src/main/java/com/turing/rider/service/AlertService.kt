package com.turing.rider.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.turing.rider.MainActivity
import com.turing.rider.R
import com.turing.rider.social.AppVisibility
import com.turing.rider.social.ChatNotifier
import com.turing.rider.social.ChatRepository
import com.turing.rider.social.SocialDirectory
import com.turing.rider.util.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Layanan siaga: menjaga proses tetap hidup dengan notifikasi kecil yang menetap, supaya listener Firebase untuk
 * chat dan undangan interkom terus berjalan walau aplikasi ditutup / "Hentikan semua & keluar" ditekan.
 * Dikecualikan dari [com.turing.rider.util.AppShutdown]; hanya mati lewat saklar di Pengaturan.
 * Pesan masuk menjadi notifikasi chat; undangan menjadi notifikasi dari [SocialDirectory].
 */
class AlertService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ChatRepository.init(this)
        SocialDirectory.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val n = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, n)
            }
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!AppSettings.liveAlerts(this)) { // dimatikan saat start sedang berjalan: foreground sudah dipanggil, lalu berhenti
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            scope.launch {
                ChatRepository.incoming.collect { m ->
                    if (AppVisibility.isForeground) return@collect
                    ChatNotifier.show(this@AlertService, m.friendId, m.callsign, ChatRepository.unread(m.friendId))
                }
            }
        }
        ChatRepository.startSync()
        SocialDirectory.startListening()
        com.turing.rider.social.GroupAlerts.startListening(this)
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val ch = NotificationChannel(CHANNEL_ID, getString(R.string.alert_channel_name), NotificationManager.IMPORTANCE_MIN).apply {
            description = getString(R.string.alert_channel_desc)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_intercom)
            .setContentTitle(getString(R.string.alert_notif_title))
            .setContentText(getString(R.string.alert_notif_text))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "turing_alerts"
        private const val NOTIFICATION_ID = 1004

        /** true selama layanan siaga hidup (dibaca ChatRepository untuk tetap mendengarkan pesan). */
        @Volatile var running = false
            private set

        /** Mulai bila diaktifkan di Pengaturan. Aman dipanggil berulang; gagal diam-diam bila OS menolak. */
        fun startIfEnabled(context: Context) {
            // Push FCM aktif: tidak perlu service permanen (hemat daya). Hentikan sisa service lama.
            if (com.turing.rider.push.PushConfig.ready) { stop(context); return }
            if (!AppSettings.liveAlerts(context)) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, AlertService::class.java))
            } catch (_: Exception) {
                // dilarang dari latar belakang oleh OS; akan dicoba lagi saat aplikasi dibuka
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, AlertService::class.java))
        }
    }
}
