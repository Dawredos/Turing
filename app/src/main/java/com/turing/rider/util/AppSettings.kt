package com.turing.rider.util

import android.content.Context

/** Pilihan pengguna dari layar Pengaturan (SharedPreferences "myturing_settings"). Aman dibaca dari mana saja. */
object AppSettings {
    private const val PREFS = "myturing_settings"
    private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
    private const val KEY_CHAT_NOTIF = "chat_notifications"
    private const val KEY_MUSIC_SHARE = "music_share"
    private const val KEY_LIVE_ALERTS = "live_alerts"
    private const val KEY_RAIN_ALERTS = "rain_alerts"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Layar tetap menyala saat GPS aktif dan peta terbuka (bawaan: ya). */
    fun keepScreenOn(c: Context): Boolean = prefs(c).getBoolean(KEY_KEEP_SCREEN_ON, true)

    fun setKeepScreenOn(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_KEEP_SCREEN_ON, on).apply()

    /** Notifikasi sistem untuk pesan chat baru (bawaan: ya). Banner di dalam aplikasi tidak terpengaruh. */
    fun chatNotifications(c: Context): Boolean = prefs(c).getBoolean(KEY_CHAT_NOTIF, true)

    fun setChatNotifications(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_CHAT_NOTIF, on).apply()

    /** "Dengar bareng": putar lagu serempak dengan rider yang tersambung lewat Interkom (bawaan: mati). */
    fun musicShare(c: Context): Boolean = prefs(c).getBoolean(KEY_MUSIC_SHARE, false)

    fun setMusicShare(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_MUSIC_SHARE, on).apply()

    /** Layanan siaga: chat & undangan realtime walau aplikasi ditutup (bawaan: ya). Tidak ikut dimatikan "Hentikan semua". */
    fun liveAlerts(c: Context): Boolean = prefs(c).getBoolean(KEY_LIVE_ALERTS, true)

    fun setLiveAlerts(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_LIVE_ALERTS, on).apply()

    /** Peringatan hujan di rute (Open-Meteo) + kirim otomatis ke rombongan (bawaan: ya). */
    fun rainAlerts(c: Context): Boolean = prefs(c).getBoolean(KEY_RAIN_ALERTS, true)

    fun setRainAlerts(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_RAIN_ALERTS, on).apply()
}
