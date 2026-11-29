package com.turing.rider.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class Track(val uri: String, val title: String)

data class MusicState(
    val queue: List<Track> = emptyList(),
    val index: Int = -1,
    /** true jika MusicService hidup dan memegang pemutar. */
    val active: Boolean = false,
    val playing: Boolean = false,
    val positionMs: Int = 0,
    val durationMs: Int = 0,
    /** Musik otomatis mengecil saat ada suara rider masuk. */
    val duckingEnabled: Boolean = true,
    /** true saat volume musik sedang diturunkan oleh auto-ducking. */
    val ducked: Boolean = false,
    val error: String? = null
) {
    val current: Track? get() = queue.getOrNull(index)
}

/** State pemutar musik satu proses: ditulis [MusicService] dan UI, dibaca UI. */
object MusicStateHolder {
    private val _state = MutableStateFlow(MusicState())
    val state: StateFlow<MusicState> = _state.asStateFlow()

    fun update(block: MusicState.() -> MusicState) = _state.update(block)

    fun setQueue(tracks: List<Track>) = update {
        copy(queue = tracks, index = if (tracks.isEmpty()) -1 else 0, positionMs = 0, durationMs = 0, error = null)
    }

    fun setDucking(enabled: Boolean) = update { copy(duckingEnabled = enabled) }
    fun setError(message: String) = update { copy(error = message) }
    fun clearError() = update { copy(error = null) }
}
