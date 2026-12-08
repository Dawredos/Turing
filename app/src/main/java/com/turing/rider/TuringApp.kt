package com.turing.rider

import android.app.Application
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import com.turing.rider.location.LocationHub
import com.turing.rider.radar.RiderProfile
import com.turing.rider.social.ChatRepository
import com.turing.rider.social.FirebaseChat
import com.turing.rider.social.FriendRepository
import org.osmdroid.config.Configuration
import java.io.File
import java.util.concurrent.Executors

class TuringApp : Application() {
    override fun onCreate() {
        super.onCreate()

        // WAJIB paling awal: setPersistenceEnabled(true) harus dipanggil sebelum pemakaian Firebase Database mana pun.
        // Persistence = antrean offline: pesan chat yang dikirim tanpa sinyal tersimpan lokal dan terkirim otomatis.
        FirebaseChat.init(this)

        RiderProfile.init(this)
        LocationHub.init(this)
        ChatRepository.init(this)
        FriendRepository.init(this)
        com.turing.rider.social.SocialDirectory.init(this)
        com.turing.rider.account.AccountManager.init(this)
        com.turing.rider.social.GroupAlerts.init(this)
        com.turing.rider.push.PushRegistrar.sync(this)
        // Tema terang saja: kontras maksimal di bawah sinar matahari
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)

        configureOsmdroid()
    }

    /**
     * Konfigurasi osmdroid dibuat sinkron (hanya set properti, tanpa I/O berat) agar sudah siap sebelum MapView
     * pertama dibuat. Pekerjaan disk (membuat folder cache) dipindah ke thread latar.
     */
    private fun configureOsmdroid() {
        val prefs = getSharedPreferences("osmdroid", Context.MODE_PRIVATE)
        val base = File(filesDir, "osmdroid")
        val tiles = File(base, "tiles")
        Configuration.getInstance().apply {
            load(this@TuringApp, prefs)
            userAgentValue = packageName // wajib: server OSM memblokir User-Agent default
            // Cache tile di penyimpanan internal (tanpa izin storage)
            osmdroidBasePath = base
            osmdroidTileCache = tiles
            // Cache tile besar agar area yang pernah dilihat tetap tampil tanpa internet
            tileFileSystemCacheMaxBytes = 500L * 1024 * 1024
            tileFileSystemCacheTrimBytes = 400L * 1024 * 1024
            // Unduh & baca cache paralel: tile muncul jauh lebih cepat
            tileDownloadThreads = 8
            tileFileSystemThreads = 8
            tileDownloadMaxQueueSize = 80
            tileFileSystemMaxQueueSize = 80
            // Cache RAM: tile layar + sedikit di luar layar (geser tidak memunculkan kotak kosong)
            cacheMapTileCount = 16
            cacheMapTileOvershoot = 16
            // Tile kedaluwarsa tetap dipakai 7 hari bila server lambat/offline (lalu disegarkan di latar)
            expirationExtendedDuration = 7L * 24 * 3600 * 1000
            isMapViewHardwareAccelerated = true
            isDebugMode = false
            isDebugMapTileDownloader = false
        }
        // Buat folder cache di thread latar (jangan blokir main thread)
        Executors.newSingleThreadExecutor { Thread(it, "MyTuring-MapInit").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
            .also { exec ->
                exec.execute { runCatching { tiles.mkdirs() } }
                exec.shutdown()
            }
    }
}
