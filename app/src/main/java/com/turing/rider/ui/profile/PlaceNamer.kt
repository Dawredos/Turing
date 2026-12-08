package com.turing.rider.ui.profile

import com.turing.rider.navigation.NominatimClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.osmdroid.util.GeoPoint

/** Nama daerah untuk riwayat perjalanan; antrean tunggal supaya patuh batas 1 permintaan/detik Nominatim. */
object PlaceNamer {
    private val mutex = Mutex()

    suspend fun name(lat: Double, lon: Double): String? {
        val p = GeoPoint(lat, lon)
        NominatimClient.cachedName(p)?.let { return it }
        return mutex.withLock {
            NominatimClient.cachedName(p) ?: withContext(Dispatchers.IO) {
                try { NominatimClient.reverse(p) } catch (e: Exception) { null }
            }.also { delay(1_100) }
        }
    }
}
