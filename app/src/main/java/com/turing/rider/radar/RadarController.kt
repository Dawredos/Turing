package com.turing.rider.radar

import android.app.Application
import android.content.Context
import android.location.Location
import android.os.SystemClock
import com.turing.rider.R
import com.turing.rider.social.FriendRepository
import com.turing.rider.social.FriendStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Mengatur Radar Rombongan: ON/OFF, pilihan mode, serta pengiriman dan penerimaan posisi teman.
 * Nama, warna, dan kode rombongan dibaca dari [RiderProfile] (bisa diubah dari layar mana pun).
 *
 *  - OFFLINE_P2P : posisi + nama + warna dikirim lewat payload Nearby (RadarHub) tiap
 *                  [RadarConfig.OFFLINE_SEND_INTERVAL_MS].
 *  - INTERNET    : sinkronisasi hemat data tiap [RadarConfig.INTERNET_SYNC_INTERVAL_MS] (10-15 dtk),
 *                  posisi hanya dikirim jika rider bergeser / sebagai detak berkala.
 *
 * Berbagi lokasi tidak pernah aktif otomatis: [RadarState.enabled] selalu mulai dari OFF.
 */
class RadarController(app: Application, private val scope: CoroutineScope) {

    private val appCtx: Context = app.applicationContext
    private val prefs = appCtx.getSharedPreferences("myturing_radar", Context.MODE_PRIVATE)
    private val internet = InternetRadarClient(RadarConfig.FIREBASE_DB_URL)

    private val _state: MutableStateFlow<RadarState>
    val state: StateFlow<RadarState>

    @Volatile private var latest: Location? = null
    private var loopJob: Job? = null
    private var internetFriends: List<Friend> = emptyList()
    private var joinedRoom: String? = null

    init {
        RiderProfile.init(appCtx)
        _state = MutableStateFlow(
            RadarState(
                mode = loadMode(),
                roomCode = RiderProfile.room.value,
                displayName = RiderProfile.name.value,
                colorArgb = RiderProfile.color.value,
                serverConfigured = internet.isConfigured
            )
        )
        state = _state.asStateFlow()

        scope.launch { RadarHub.offlineFriends.collect { publishFriends() } }
        scope.launch { RadarHub.linkActive.collect { link -> _state.update { it.copy(p2pLinkActive = link) } } }

        // Kode rombongan berubah (dari layar mana pun): keluar dari ruang lama, mulai ruang baru
        scope.launch {
            RiderProfile.room.drop(1).collect { code ->
                leaveRoom()
                internetFriends = emptyList()
                _state.update { it.copy(roomCode = code, error = null) }
                restartLoop()
                publishFriends()
            }
        }
        // Nama/warna berubah: perbarui state dan kirim segera agar teman langsung melihatnya
        scope.launch {
            RiderProfile.name.drop(1).collect { name ->
                _state.update { it.copy(displayName = name) }
                pushNow()
            }
        }
        scope.launch {
            RiderProfile.color.drop(1).collect { color ->
                _state.update { it.copy(colorArgb = color) }
                pushNow()
            }
        }
        // Buang teman yang sudah lama tidak memperbarui posisi
        scope.launch {
            while (isActive) {
                delay(5_000)
                publishFriends()
            }
        }
    }

    // ---------------------------------------------------------------- kontrol dari UI

    fun setEnabled(on: Boolean) {
        if (_state.value.enabled == on) return
        _state.update { it.copy(enabled = on, error = null, sosActive = if (on) it.sosActive else false) }
        if (!on) {
            internetFriends = emptyList()
            leaveRoom()
        }
        restartLoop()
        publishFriends()
    }

    /** Nyalakan/matikan siaran SOS. SOS otomatis menyalakan radar dan langsung mengirim posisi. */
    fun setSos(on: Boolean) {
        if (_state.value.sosActive == on) return
        _state.update { it.copy(sosActive = on) }
        if (on && !_state.value.enabled) setEnabled(true)
        pushNow()
    }

    fun setInternetMode(on: Boolean) {
        val mode = if (on) RadarMode.INTERNET else RadarMode.OFFLINE_P2P
        if (_state.value.mode == mode) return
        prefs.edit().putString(KEY_MODE, mode.name).apply()
        leaveRoom()
        internetFriends = emptyList()
        _state.update { it.copy(mode = mode, error = null) }
        restartLoop()
        publishFriends()
    }

    /** Dipanggil MapViewModel setiap ada posisi GPS baru. */
    fun onOwnLocation(loc: Location) {
        latest = loc
    }

    /** Hapus jejak di server dan hentikan semua pekerjaan (dipanggil saat ViewModel dibuang). */
    fun shutdown() {
        loopJob?.cancel()
        leaveRoom()
    }

    // ---------------------------------------------------------------- loop kirim/terima

    private fun restartLoop() {
        loopJob?.cancel()
        val s = _state.value
        if (!s.enabled) return
        loopJob = scope.launch {
            when (s.mode) {
                RadarMode.OFFLINE_P2P -> offlineLoop()
                RadarMode.INTERNET -> internetLoop(s.roomCode)
            }
        }
    }

    private suspend fun CoroutineScope.offlineLoop() {
        while (isActive) {
            latest?.let { RadarHub.sendOffline(it.toFix()) }
            delay(RadarConfig.OFFLINE_SEND_INTERVAL_MS)
        }
    }

    private suspend fun CoroutineScope.internetLoop(room: String) {
        if (!internet.isConfigured) {
            _state.update { it.copy(error = appCtx.getString(R.string.radar_server_missing)) }
            return
        }
        var lastPushLoc: Location? = null
        var lastPushAt = 0L
        var failures = 0

        while (isActive) {
            val loc = latest
            val nowMono = SystemClock.elapsedRealtime()
            val prev = lastPushLoc
            val moved = loc != null &&
                (prev == null || loc.distanceTo(prev) >= RadarConfig.INTERNET_MOVE_THRESHOLD_M)
            val sos = _state.value.sosActive
            val push = loc != null && (moved || sos || nowMono - lastPushAt >= RadarConfig.INTERNET_HEARTBEAT_MS)
            val fix = if (push && loc != null) loc.toFix() else null

            try {
                val friends = withContext(Dispatchers.IO) {
                    if (fix != null) internet.push(room, RiderProfile.riderId, fix.name, fix.color, fix)
                    internet.pull(room, RiderProfile.riderId)
                }
                if (fix != null) {
                    lastPushLoc = loc
                    lastPushAt = nowMono
                    joinedRoom = room
                }
                internetFriends = friends
                val nowMs = System.currentTimeMillis()
                friends.forEach { f ->
                    val id = f.id.removePrefix("net:")
                    if (nowMs - f.updatedAt < FriendStatus.ONLINE_MS) FriendRepository.onPaired(id, f.name, f.color, f.updatedAt)
                    FriendRepository.touchSeen(id, f.updatedAt)
                }
                failures = 0
                _state.update { it.copy(error = null, lastSyncMs = System.currentTimeMillis()) }
                publishFriends()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
                if (failures >= 2) {
                    _state.update { it.copy(error = appCtx.getString(R.string.radar_net_error)) }
                }
            }
            delay(RadarConfig.INTERNET_SYNC_INTERVAL_MS)
        }
    }

    /** Kirim profil/posisi sekarang (tanpa menunggu siklus berikutnya) setelah nama/warna diganti. */
    private fun pushNow() {
        val s = _state.value
        val loc = latest ?: return
        if (!s.enabled) return
        val fix = loc.toFix()
        when (s.mode) {
            RadarMode.OFFLINE_P2P -> RadarHub.sendOffline(fix)
            RadarMode.INTERNET -> {
                if (!internet.isConfigured) return
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            internet.push(s.roomCode, RiderProfile.riderId, fix.name, fix.color, fix)
                        }
                        joinedRoom = s.roomCode
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) { /* siklus berikutnya akan mencoba lagi */ }
                }
            }
        }
    }

    // ---------------------------------------------------------------- util

    private fun publishFriends() {
        val now = System.currentTimeMillis()
        val s = _state.value
        val list = when {
            !s.enabled -> emptyList()
            s.mode == RadarMode.OFFLINE_P2P ->
                RadarHub.offlineFriends.value.values.filter { now - it.updatedAt < RadarConfig.STALE_OFFLINE_MS }
            else -> internetFriends.filter { now - it.updatedAt < RadarConfig.STALE_INTERNET_MS }
        }
        val sorted = list.sortedBy { it.name.lowercase() }
        _state.update { if (it.friends == sorted) it else it.copy(friends = sorted) }
    }

    private fun leaveRoom() {
        val room = joinedRoom ?: return
        joinedRoom = null
        if (!internet.isConfigured) return
        Thread {
            try { internet.leave(room, RiderProfile.riderId) } catch (_: Exception) { }
        }.start()
    }

    private fun Location.toFix() = RadarFix(
        lat = latitude,
        lon = longitude,
        bearing = if (hasBearing()) bearing else -1f,
        speedMs = if (hasSpeed()) speed else 0f,
        timeMs = System.currentTimeMillis(),
        name = RiderProfile.name.value,
        color = RiderProfile.color.value,
        sos = _state.value.sosActive
    )

    private fun loadMode(): RadarMode =
        runCatching { RadarMode.valueOf(prefs.getString(KEY_MODE, null) ?: "") }
            .getOrDefault(RadarMode.OFFLINE_P2P)

    private companion object {
        const val KEY_MODE = "mode"
    }
}
