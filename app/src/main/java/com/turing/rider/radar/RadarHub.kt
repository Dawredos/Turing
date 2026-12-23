package com.turing.rider.radar

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Jembatan satu proses antara IntercomService (pemilik koneksi Nearby) dan Radar di peta.
 *
 *  - Service memasang [setSender] saat P2P aktif, dan memanggil [onRemoteFix] saat posisi rider lain tiba.
 *  - RadarController (peta) memakai [sendOffline] untuk membagikan posisi sendiri dan
 *    membaca [offlineFriends] untuk menampilkan teman.
 */
object RadarHub {

    private val _offlineFriends = MutableStateFlow<Map<String, Friend>>(emptyMap())
    val offlineFriends: StateFlow<Map<String, Friend>> = _offlineFriends.asStateFlow()

    private val _internetFriends = MutableStateFlow<List<Friend>>(emptyList())
    /** Posisi rider mode Internet (diisi RadarController). Dipakai peringatan jarak interkom; kosong bila radar mati. */
    val internetFriends: StateFlow<List<Friend>> = _internetFriends.asStateFlow()
    fun setInternetFriends(list: List<Friend>) { _internetFriends.value = list }

    private val _linkActive = MutableStateFlow(false)
    val linkActive: StateFlow<Boolean> = _linkActive.asStateFlow()

    @Volatile private var sender: ((RadarFix) -> Unit)? = null

    /** Dipasang service saat P2P siap; null saat P2P mati (daftar teman ikut dikosongkan). */
    fun setSender(newSender: ((RadarFix) -> Unit)?) {
        sender = newSender
        _linkActive.value = newSender != null
        if (newSender == null) _offlineFriends.value = emptyMap()
    }

    /** @return false jika P2P belum aktif. */
    fun sendOffline(fix: RadarFix): Boolean {
        val s = sender ?: return false
        s(fix)
        return true
    }

    /** [fallbackName] = nama perangkat dari Nearby, dipakai jika pengirim belum mengirim nama profil. */
    fun onRemoteFix(peerId: String, fallbackName: String, fix: RadarFix) {
        val id = "p2p:$peerId"
        val friend = Friend(
            id = id,
            name = fix.name.ifBlank { fallbackName },
            color = if (fix.color != 0) fix.color else RadarPalette.forId(id),
            lat = fix.lat,
            lon = fix.lon,
            bearing = fix.bearing,
            speedKmh = Math.round(fix.speedMs * 3.6f),
            updatedAt = System.currentTimeMillis(),
            sos = fix.sos
        )
        _offlineFriends.update { it + (id to friend) }
    }

    fun removePeer(peerId: String) {
        _offlineFriends.update { it - "p2p:$peerId" }
    }
}
