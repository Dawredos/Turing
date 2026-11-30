package com.turing.rider.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class Track(val uri: String, val title: String)

/** REPEAT_ONE = ulang lagu yang sama terus; AUTO_NEXT = lanjut ke lagu berikutnya, kembali ke awal daftar di akhir. */
enum class PlaybackMode { REPEAT_ONE, AUTO_NEXT }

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
    val playbackMode: PlaybackMode = PlaybackMode.AUTO_NEXT,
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

    fun togglePlaybackMode() = update {
        copy(playbackMode = if (playbackMode == PlaybackMode.REPEAT_ONE) PlaybackMode.AUTO_NEXT else PlaybackMode.REPEAT_ONE)
    }

    /** Tambah lagu ke perpustakaan (tanpa duplikat, lagu yang sedang diputar tidak terganggu). @return jumlah lagu baru. */
    fun addTracks(tracks: List<Track>): Int {
        var added = 0
        update {
            val known = queue.map { it.uri }.toHashSet()
            val fresh = tracks.filter { known.add(it.uri) }
            added = fresh.size
            val merged = queue + fresh
            copy(queue = merged, index = if (index < 0 && merged.isNotEmpty()) 0 else index, error = null)
        }
        return added
    }

    fun clearQueue() = update { copy(queue = emptyList(), index = -1, positionMs = 0, durationMs = 0, playing = false) }
    fun setError(message: String) = update { copy(error = message) }
    fun clearError() = update { copy(error = null) }
}
