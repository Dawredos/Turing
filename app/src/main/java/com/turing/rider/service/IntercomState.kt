package com.turing.rider.service

import com.turing.rider.audio.BoostScale
import com.turing.rider.audio.EffectStatus
import com.turing.rider.awareness.BatteryInfo
import com.turing.rider.awareness.PeerQuality
import com.turing.rider.hotspot.HotspotPhase
import com.turing.rider.hotspot.HotspotRole
import com.turing.rider.p2p.Peer
import com.turing.rider.voice.AudioQualityMode
import com.turing.rider.voice.NetStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class IntercomStatus { OFF, STARTING, ACTIVE, STOPPING }

/**
 * P2P = Nearby Connections tanpa internet; INTERNET = WebRTC peer-to-peer (signaling Firebase, tanpa server relay);
 * HOTSPOT = Wi-Fi hotspot lokal (LAN Only): Host membuat room + hotspot, klien scan QR. Tanpa internet/Firebase/STUN/TURN.
 */
enum class IntercomTransport { P2P, INTERNET, HOTSPOT }

data class IntercomState(
    val status: IntercomStatus = IntercomStatus.OFF,
    val transport: IntercomTransport = IntercomTransport.P2P,
    /** Hanya bermakna di mode INTERNET: true jika sudah tersambung ke Firebase (kanal signaling WebRTC). */
    val signalingConnected: Boolean = false,
    /** Hanya bermakna di mode INTERNET: Menyambung / Tersambung / Gagal (UI menampilkan tombol Coba lagi). */
    val netStatus: NetStatus = NetStatus.IDLE,
    /** Mode kualitas audio Interkom Internet: HD Real-Time atau Stabil / Anti-Lag. */
    val audioMode: AudioQualityMode = AudioQualityMode.DEFAULT,
    val peers: List<Peer> = emptyList(),
    val muted: Boolean = false,
    val transmitting: Boolean = false,
    /** true saat ada suara rider lain yang sedang terdengar; dipakai auto-ducking musik. */
    val incomingVoice: Boolean = false,
    /** Penguat volume suara rider, 0..300% (300% = +24 dB). */
    val boostPercent: Int = BoostScale.DEFAULT_PERCENT,
    val effects: EffectStatus = EffectStatus(),
    /** Pesan galat sekali tampil; UI memanggil [IntercomStateHolder.clearError] setelah menampilkannya. */
    val error: String? = null,
    // ---- Mode Hotspot (LAN Only); hanya bermakna saat transport == HOTSPOT ----
    val hotspotRole: HotspotRole = HotspotRole.HOST,
    val hotspotPhase: HotspotPhase = HotspotPhase.IDLE,
    /** Penjelasan fase (mis. alasan gagal). */
    val hotspotDetail: String? = null,
    /** Host: teks QR pairing (jaringan + Room ID + endpoint + token sementara). */
    val hotspotQr: String? = null,
    val hotspotSsid: String? = null,
    val hotspotRoom: String? = null,
    val hotspotQrExpiresAtMs: Long = 0L,
    // ---- Kualitas koneksi + baterai per rider (kunci = Peer.id) ----
    val peerQuality: Map<String, PeerQuality> = emptyMap(),
    val peerBattery: Map<String, BatteryInfo> = emptyMap()
)

/**
 * State interkom satu proses: ditulis oleh [IntercomService] (dan UI untuk mute/boost),
 * dibaca UI lewat [state]. Service memantau [IntercomState.muted] & [IntercomState.boostPercent]
 * lalu menerapkannya ke AudioEngine, jadi UI cukup mengubah state ini.
 */
object IntercomStateHolder {
    private val _state = MutableStateFlow(IntercomState())
    val state: StateFlow<IntercomState> = _state.asStateFlow()

    fun update(block: IntercomState.() -> IntercomState) = _state.update(block)

    fun setMuted(muted: Boolean) = update { copy(muted = muted) }
    fun setBoostPercent(percent: Int) = update { copy(boostPercent = percent.coerceIn(0, BoostScale.MAX_PERCENT)) }
    /** Hanya berlaku saat interkom mati; saat aktif, pergantian ditolak. */
    fun setTransport(transport: IntercomTransport) = update {
        if (status == IntercomStatus.OFF) copy(transport = transport) else this
    }
    fun setAudioMode(mode: AudioQualityMode) = update { copy(audioMode = mode) }
    /** Hanya berlaku saat interkom mati. */
    fun setHotspotRole(role: HotspotRole) = update { if (status == IntercomStatus.OFF) copy(hotspotRole = role) else this }
    fun setError(message: String) = update { copy(error = message) }
    fun clearError() = update { copy(error = null) }

    /** Kembali ke kondisi mati; pengaturan mute/volume dan galat terakhir dipertahankan. */
    fun reset() = update {
        IntercomState(
            muted = muted, boostPercent = boostPercent, transport = transport,
            audioMode = audioMode, error = error, hotspotRole = hotspotRole
        )
    }
}
