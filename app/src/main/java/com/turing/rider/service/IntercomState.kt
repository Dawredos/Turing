package com.turing.rider.service

import com.turing.rider.audio.BoostScale
import com.turing.rider.audio.EffectStatus
import com.turing.rider.p2p.Peer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class IntercomStatus { OFF, STARTING, ACTIVE, STOPPING }

/** P2P = Nearby Connections tanpa internet; INTERNET = WebRTC peer-to-peer (signaling Firebase, tanpa server relay). */
enum class IntercomTransport { P2P, INTERNET }

data class IntercomState(
    val status: IntercomStatus = IntercomStatus.OFF,
    val transport: IntercomTransport = IntercomTransport.P2P,
    /** Hanya bermakna di mode INTERNET: true jika sudah tersambung ke Firebase (kanal signaling WebRTC). */
    val signalingConnected: Boolean = false,
    val peers: List<Peer> = emptyList(),
    val muted: Boolean = false,
    val transmitting: Boolean = false,
    /** true saat ada suara rider lain yang sedang terdengar; dipakai auto-ducking musik. */
    val incomingVoice: Boolean = false,
    /** Penguat volume suara rider, 0..300% (300% = +24 dB). */
    val boostPercent: Int = BoostScale.DEFAULT_PERCENT,
    val effects: EffectStatus = EffectStatus(),
    /** Pesan galat sekali tampil; UI memanggil [IntercomStateHolder.clearError] setelah menampilkannya. */
    val error: String? = null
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
    fun setError(message: String) = update { copy(error = message) }
    fun clearError() = update { copy(error = null) }

    /** Kembali ke kondisi mati; pengaturan mute/volume dan galat terakhir dipertahankan. */
    fun reset() = update {
        IntercomState(muted = muted, boostPercent = boostPercent, transport = transport, error = error)
    }
}
