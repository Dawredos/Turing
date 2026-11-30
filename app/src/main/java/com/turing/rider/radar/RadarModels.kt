package com.turing.rider.radar

enum class RadarMode { OFFLINE_P2P, INTERNET }

/** Pilihan warna marker rider. Disimpan & dikirim sebagai ARGB Int. */
object RadarPalette {
    val COLORS: IntArray = intArrayOf(
        0xFF059669.toInt(), // hijau
        0xFF2563EB.toInt(), // biru
        0xFFF97316.toInt(), // oranye
        0xFFDC2626.toInt(), // merah
        0xFF7C3AED.toInt(), // ungu
        0xFFDB2777.toInt(), // merah muda
        0xFF0891B2.toInt(), // tosca
        0xFFCA8A04.toInt()  // emas
    )

    /** Warna bawaan yang stabil untuk satu ID (dipakai bila pengirim belum mengirim warna). */
    fun forId(id: String): Int = COLORS[(id.hashCode() and 0x7FFFFFFF) % COLORS.size]
}

/** Satu titik posisi rider. [bearing] = -1 jika arah belum diketahui. [name]/[color] = profil pengirim. */
data class RadarFix(
    val lat: Double,
    val lon: Double,
    val bearing: Float,
    val speedMs: Float,
    val timeMs: Long,
    val name: String = "",
    val color: Int = 0,
    val sos: Boolean = false
)

/** Teman di radar. [updatedAt] = waktu (jam ponsel ini) posisi terakhir diterima. */
data class Friend(
    val id: String,
    val name: String,
    val color: Int,
    val lat: Double,
    val lon: Double,
    val bearing: Float,
    val speedKmh: Int,
    val updatedAt: Long,
    val sos: Boolean = false
) {
    val viaP2p: Boolean get() = id.startsWith("p2p:")

    /** Online = posisi terbaru masih segar. Setelah itu tampil sebagai offline (abu-abu) sampai dibuang. */
    fun isOnline(now: Long): Boolean =
        now - updatedAt < if (viaP2p) RadarConfig.ONLINE_P2P_MS else RadarConfig.ONLINE_INTERNET_MS
}

data class RadarState(
    val enabled: Boolean = false,
    val mode: RadarMode = RadarMode.OFFLINE_P2P,
    val roomCode: String = "",
    val displayName: String = "",
    val colorArgb: Int = RadarPalette.COLORS[0],
    val friends: List<Friend> = emptyList(),
    /** true jika koneksi P2P (Interkom) sedang aktif dan bisa dipakai membagikan posisi. */
    val p2pLinkActive: Boolean = false,
    val serverConfigured: Boolean = false,
    val lastSyncMs: Long = 0L,
    /** true jika rider ini sedang menyiarkan SOS. */
    val sosActive: Boolean = false,
    val error: String? = null
)
