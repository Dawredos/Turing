package com.turing.rider.radar

/**
 * Kebijakan kirim posisi Mode Offline (Nearby/Hotspot). Murni, tanpa Android, agar bisa diuji.
 *  - Bergerak : kirim tiap fix GPS baru, jeda minimal [RadarConfig.OFFLINE_MOVING_MIN_GAP_MS] (~1 dtk).
 *  - Diam     : detak tiap [RadarConfig.OFFLINE_SEND_INTERVAL_MS] (3 dtk) seperti sebelumnya.
 * Detak tidak mengirim ulang bila baru saja ada kiriman (menghindari dobel).
 */
object OfflineSendPolicy {
    /** Fix GPS baru tiba. [speedMs] null = fix tanpa data kecepatan (dianggap diam). */
    fun shouldSendOnFix(nowMs: Long, lastSentMs: Long, speedMs: Float?): Boolean =
        speedMs != null && speedMs >= RadarConfig.MOVING_SPEED_MS &&
            nowMs - lastSentMs >= RadarConfig.OFFLINE_MOVING_MIN_GAP_MS

    /** Pemeriksa detak (loop 3 dtk). Toleransi 0,5 dtk agar tidak terlewat karena jitter jadwal. */
    fun shouldSendOnHeartbeat(nowMs: Long, lastSentMs: Long): Boolean =
        nowMs - lastSentMs >= RadarConfig.OFFLINE_SEND_INTERVAL_MS - 500L
}
