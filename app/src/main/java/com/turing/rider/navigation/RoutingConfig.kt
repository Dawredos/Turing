package com.turing.rider.navigation

/**
 * Pengaturan layanan peta gratis.
 *
 * - OSRM demo server: gratis tanpa API key, cukup untuk pemakaian ringan. Untuk pemakaian
 *   banyak pengguna, jalankan server OSRM sendiri lalu ganti [OSRM_BASE_URL].
 * - Nominatim (OpenStreetMap): geocoding gratis; wajib User-Agent dan maksimal 1 permintaan/detik,
 *   jadi pencarian hanya dijalankan saat pengguna menekan tombol cari (bukan tiap huruf).
 */
object RoutingConfig {
    const val OSRM_BASE_URL = "https://router.project-osrm.org"
    const val NOMINATIM_BASE_URL = "https://nominatim.openstreetmap.org"
    const val USER_AGENT = "MyTuring/1.1 (Android; com.turing.rider)"
}
