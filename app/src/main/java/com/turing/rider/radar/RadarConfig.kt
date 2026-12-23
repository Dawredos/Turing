package com.turing.rider.radar

/**
 * Pengaturan Radar Rombongan.
 *
 * MODE OFFLINE (P2P) tidak butuh pengaturan apa pun.
 *
 * MODE INTERNET memakai Firebase Realtime Database. Posisi realtime lewat SDK (listener + setValue);
 * presence/teman di ChatRepository masih lewat REST ([InternetRadarClient]).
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
    /** Dipakai FCM (push): Project ID dan Sender ID (= nomor proyek, bagian tengah FIREBASE_APP_ID). */
    const val FIREBASE_PROJECT_ID = "myturing-a040e"
    const val FIREBASE_SENDER_ID = "526513096520"
    const val FIREBASE_API_KEY = "AIzaSyBjVmwsOtYTGamOVtlO--ZlTo-UyPyvJaU"

    /**
     * Jeda siklus presence/teman di ChatRepository (beat + presence lewat REST). TIDAK lagi dipakai untuk posisi radar:
     * posisi rider kini dikirim/diterima realtime lewat Firebase SDK (lihat [RoomLocationSync]).
     */
    const val INTERNET_SYNC_INTERVAL_MS = 12_000L

    // ---- Kebijakan kirim posisi Mode Internet (RadarController) ----

    /** Batas minimal antar-kirim (kecuali SOS yang dikirim seketika). */
    const val INTERNET_SEND_MIN_GAP_MS = 1_500L

    /** Rider bergerak: kirim bila sudah selama ini sejak kirim terakhir, walau belum bergeser 5 m. */
    const val INTERNET_SEND_INTERVAL_MS = 3_000L

    /** Rider diam: detak berkala ini menandakan masih online. */
    const val INTERNET_HEARTBEAT_MS = 15_000L

    /** Kirim bila bergeser minimal sekian meter dari posisi terkirim terakhir. */
    const val INTERNET_MOVE_THRESHOLD_M = 5f

    /** Kirim bila kecepatan berubah sebesar ini (m/s), mis. berhenti di lampu merah, agar penerima tidak "melayang". */
    const val INTERNET_SPEED_STEP_MS = 1.0f

    /** Di bawah kecepatan ini (m/s) dan belum bergeser 5 m, rider dianggap diam: hanya detak 15 dtk. */
    const val MOVING_SPEED_MS = 0.8f

    /** Jeda kirim posisi di Mode Offline (P2P tidak memakai kuota). */
    const val OFFLINE_SEND_INTERVAL_MS = 3_000L

    /**
     * Mode Offline saat BERGERAK: kirim tiap fix GPS baru (GPS memperbarui ±1 dtk), dengan jeda minimal ini agar fix yang
     * datang berdempetan tidak dikirim dobel. Saat diam tetap detak [OFFLINE_SEND_INTERVAL_MS].
     */
    const val OFFLINE_MOVING_MIN_GAP_MS = 900L

    /** Teman dianggap ONLINE jika posisi terakhirnya lebih baru dari ini; lewat itu tampil OFFLINE (abu-abu). */
    const val ONLINE_P2P_MS = 12_000L
    const val ONLINE_INTERNET_MS = 70_000L // jauh di atas detak 15 dtk: toleran terhadap Doze/sinyal lemah

    /** Teman offline dibuang dari radar setelah selang ini (selama itu "terakhir terlihat" tetap bisa dilihat). */
    const val STALE_OFFLINE_MS = 5 * 60_000L
    const val STALE_INTERNET_MS = 10 * 60_000L
}
