package com.turing.rider.voice

/**
 * Mode kualitas audio Interkom Internet (WebRTC). Menggantikan mode "hemat data" lama
 * (Opus 24 kbps + DTX): sekarang pilihannya antara kualitas/latensi dan kestabilan.
 *
 * - [HD_REALTIME]: bitrate Opus tinggi, buffer jitter minimal (nyaris tanpa delay). Untuk 4G/5G kuat.
 * - [STABLE]: bitrate lebih rendah + buffer jitter adaptif 0,5-1 dtk agar tidak putus/pecah di sinyal lemah.
 *
 * Pergantian mode berlaku seketika tanpa menyambung ulang (bitrate kirim lewat RtpSender, buffer lewat RtpReceiver).
 */
enum class AudioQualityMode(
    val key: String,
    /** Batas bitrate kirim Opus (bps). */
    val sendBitrateBps: Int,
    /** Delay minimum buffer jitter penerima (detik). */
    val minJitterDelayS: Double,
    /** Batas atas penyesuaian adaptif buffer jitter (detik). Sama dengan min = tidak adaptif. */
    val maxJitterDelayS: Double
) {
    HD_REALTIME("hd", 64_000, 0.0, 0.0),
    STABLE("stable", 32_000, 0.5, 1.0);

    companion object {
        val DEFAULT = HD_REALTIME
        fun fromKey(key: String?): AudioQualityMode = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

/** Status sambungan Interkom Internet untuk ditampilkan di UI. */
enum class NetStatus { IDLE, CONNECTING, CONNECTED, FAILED }
