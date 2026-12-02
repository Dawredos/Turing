package com.turing.rider.location

import android.location.Location

data class TrackingState(
    val isTracking: Boolean = false,
    val speedKmh: Int = 0,
    val maxSpeedKmh: Int = 0,
    val tripMeters: Float = 0f,
    /** Naik setiap kali perjalanan di-reset, agar UI tahu harus menggambar ulang jalur. */
    val tripId: Int = 0,
    val pointCount: Int = 0,
    /** Fix untuk speedometer/trip/navigasi (akurasi <= 30 m). Perilaku lama, tidak berubah. */
    val lastLocation: Location? = null,
    /**
     * Fix untuk Radar Rombongan (akurasi <= 100 m). Salinan dengan kecepatan dan arah SUDAH terisi:
     * bila perangkat tidak memberi speed/bearing, dihitung dari dua fix berurutan.
     */
    val radarFix: Location? = null
)
