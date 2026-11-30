package com.turing.rider.radar

/**
 * Pengaturan Radar Rombongan.
 *
 * MODE OFFLINE (P2P) tidak butuh pengaturan apa pun.
 *
 * MODE INTERNET (Hemat Data) memakai Firebase Realtime Database lewat REST (tanpa SDK).
 * Pastikan Rules database sudah diatur seperti di README_MYTURING.md
 * (hanya path rooms/<kode-rombongan> yang terbuka).
 * Garis miring di akhir URL boleh ada; akan dibuang otomatis oleh InternetRadarClient.
 */
object RadarConfig {
    const val FIREBASE_DB_URL = "https://myturing-a040e-default-rtdb.asia-southeast1.firebasedatabase.app"

    /**
     * Dipakai Firebase SDK (chat Realtime Database + persistence offline) tanpa google-services.json.
     * Ganti FIREBASE_APP_ID dengan "App ID" aplikasi Android di Firebase Console -> Project settings
     * (format 1:1234567890:android:abcdef...). FIREBASE_API_KEY boleh kosong untuk database tanpa Auth.
     * Jika Anda memasang google-services.json + plugin com.google.gms.google-services, nilai ini diabaikan.
     */
    const val FIREBASE_APP_ID = "1:526513096520:android:55acff550f5d58f76ad57d"
    const val FIREBASE_API_KEY = "AIzaSyBjVmwsOtYTGamOVtlO--ZlTo-UyPyvJaU"

    /** Jeda sinkronisasi Mode Internet (kirim posisi + ambil posisi teman). 10-15 detik hemat kuota. */
    const val INTERNET_SYNC_INTERVAL_MS = 12_000L

    /** Saat rider diam, posisi tidak dikirim ulang kecuali lewat dari jeda "detak" ini (menandakan masih online). */
    const val INTERNET_HEARTBEAT_MS = 45_000L

    /** Posisi baru baru dikirim jika bergeser minimal sekian meter dari posisi terkirim terakhir. */
    const val INTERNET_MOVE_THRESHOLD_M = 15f

    /** Jeda kirim posisi di Mode Offline (P2P tidak memakai kuota). */
    const val OFFLINE_SEND_INTERVAL_MS = 3_000L

    /** Teman dianggap ONLINE jika posisi terakhirnya lebih baru dari ini; lewat itu tampil OFFLINE (abu-abu). */
    const val ONLINE_P2P_MS = 12_000L
    const val ONLINE_INTERNET_MS = 70_000L // > detak 45 dtk + jeda sinkron 12 dtk

    /** Teman offline dibuang dari radar setelah selang ini (selama itu "terakhir terlihat" tetap bisa dilihat). */
    const val STALE_OFFLINE_MS = 5 * 60_000L
    const val STALE_INTERNET_MS = 10 * 60_000L
}
