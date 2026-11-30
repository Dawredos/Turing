package com.turing.rider

import android.app.Application
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import com.turing.rider.radar.RiderProfile
import com.turing.rider.social.ChatRepository
import com.turing.rider.social.FriendRepository
import org.osmdroid.config.Configuration
import java.io.File

class TuringApp : Application() {
    override fun onCreate() {
        super.onCreate()
        RiderProfile.init(this)
        ChatRepository.init(this)
        FriendRepository.init(this)
        // Tema terang saja: kontras maksimal di bawah sinar matahari
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)

        val prefs = getSharedPreferences("osmdroid", Context.MODE_PRIVATE)
        Configuration.getInstance().apply {
            load(this@TuringApp, prefs)
            userAgentValue = packageName
            // Cache tile di penyimpanan internal (tanpa izin storage)
            osmdroidBasePath = File(filesDir, "osmdroid")
            osmdroidTileCache = File(osmdroidBasePath, "tiles")
            // Cache tile besar agar area yang pernah dilihat tetap tampil tanpa internet
            tileFileSystemCacheMaxBytes = 500L * 1024 * 1024
            tileFileSystemCacheTrimBytes = 400L * 1024 * 1024
        }
    }
}
