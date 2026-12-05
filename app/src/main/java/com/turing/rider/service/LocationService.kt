package com.turing.rider.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.turing.rider.MainActivity
import com.turing.rider.R
import com.turing.rider.location.LocationHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Foreground service bertipe `location`: menjaga proses tetap hidup dan tidak dibatasi sistem saat layar mati
 * atau aplikasi di latar belakang, sehingga GPS + pengiriman posisi radar terus berjalan.
 *
 * Service TIDAK memiliki callback lokasi: [LocationHub] yang memilikinya. Service hanya
 *  - menampilkan notifikasi ongoing (channel sendiri),
 *  - menahan wake lock parsial (dengan batas waktu),
 *  - berhenti sendiri begitu [LocationHub] berhenti melacak (tanpa stopService dari luar, supaya tidak
 *    menabrak aturan "startForegroundService harus diikuti startForeground").
 */
class LocationService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var foregroundStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        // Langsung foreground di onCreate: aman bila GPS dimatikan sebelum onStartCommand sempat berjalan
        if (!enterForeground()) {
            stopSelf()
            return
        }
        scope.launch {
            LocationHub.state.map { it.isTracking }.distinctUntilChanged().collect { tracking ->
                if (!tracking) {
                    Log.i(LocationHub.TAG, "LocationService: pelacakan berhenti, service ikut berhenti")
                    stopSelfCleanly()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Wajib memanggil startForeground secepatnya setelah startForegroundService(), apa pun yang terjadi sesudahnya
        if (!enterForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> {
                LocationHub.requestStopAll()
                stopSelfCleanly()
            }
            else -> {
                if (!LocationHub.state.value.isTracking) {
                    stopSelfCleanly() // diminta start, tetapi GPS sudah dimatikan
                } else {
                    acquireWakeLock()
                }
            }
        }
        return START_NOT_STICKY // jangan hidup kembali sendiri tanpa UI: GPS hanya dinyalakan pengguna
    }

    override fun onDestroy() {
        scope.cancel()
        releaseWakeLock()
        foregroundStarted = false
        Log.i(LocationHub.TAG, "LocationService: dihancurkan, wake lock dilepas")
        super.onDestroy()
    }

    private fun stopSelfCleanly() {
        releaseWakeLock()
        if (foregroundStarted) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        stopSelf()
    }

    private fun enterForeground(): Boolean {
        if (foregroundStarted) return true
        return try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
            foregroundStarted = true
            Log.i(LocationHub.TAG, "LocationService: foreground (type location) aktif")
            true
        } catch (e: Exception) {
            // Mis. izin lokasi dicabut (Android 14 melempar SecurityException) atau start dari latar dilarang
            Log.w(LocationHub.TAG, "LocationService: startForeground gagal", e)
            false
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MyTuring:Location").apply {
            setReferenceCounted(false)
            acquire(MAX_WAKELOCK_MS)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    // ---------------------------------------------------------------- notifikasi

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.loc_channel_name), NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.loc_channel_desc)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, LocationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_my_location)
            .setContentTitle(getString(R.string.loc_notif_title))
            .setContentText(getString(R.string.loc_notif_text))
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.loc_notif_stop), stop)
            .build()
    }

    // ---------------------------------------------------------------- API luar

    companion object {
        private const val ACTION_START = "com.turing.rider.action.LOCATION_START"
        private const val ACTION_STOP = "com.turing.rider.action.LOCATION_STOP"

        private const val CHANNEL_ID = "turing_location"
        private const val NOTIFICATION_ID = 1003 // Interkom = 1001, Musik = 1002
        private const val MAX_WAKELOCK_MS = 12 * 60 * 60 * 1000L

        /**
         * Panggil saat aplikasi terlihat (dari UI) dan izin lokasi sudah diberikan.
         * @return false jika service tidak bisa dijalankan; pelacakan tetap berjalan selama aplikasi di depan.
         */
        fun start(context: Context): Boolean {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) return false
            return try {
                ContextCompat.startForegroundService(
                    context, Intent(context, LocationService::class.java).setAction(ACTION_START)
                )
                true
            } catch (e: Exception) {
                Log.w(LocationHub.TAG, "LocationService.start gagal", e)
                false
            }
        }
    }
}
