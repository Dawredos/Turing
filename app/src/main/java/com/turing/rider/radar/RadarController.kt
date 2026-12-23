package com.turing.rider.radar

import android.app.Application
import android.content.Context
import android.location.Location
import android.os.SystemClock
import android.util.Log
import com.turing.rider.R
import com.turing.rider.location.LocationHub
import com.turing.rider.social.FriendRepository
import com.turing.rider.social.FriendStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Mengatur Radar Rombongan: ON/OFF, pilihan mode, serta pengiriman dan penerimaan posisi teman.
 * Nama, warna, dan kode rombongan dibaca dari [RiderProfile] (bisa diubah dari layar mana pun).
 *
 *  - OFFLINE_P2P : posisi + nama + warna dikirim lewat payload Nearby (RadarHub) tiap
 *                  [RadarConfig.OFFLINE_SEND_INTERVAL_MS].
 *  - INTERNET    : realtime lewat Firebase SDK ([RoomLocationSync]). Teman diterima lewat ChildEventListener dan
 *                  langsung dipublikasikan; posisi sendiri dikirim per fix baru menurut kebijakan di [onInternetFix]
 *                  (>= 5 m, atau >= 3 dtk saat bergerak, jeda minimal 1,5 dtk, detak 15 dtk saat diam, SOS seketika).
 *
 * Posisi sendiri DIKUMPULKAN dari [LocationHub] (bukan dikirim oleh MapViewModel), jadi tetap mengalir selama
 * LocationService hidup, walau layar mati.
 *
 * Berbagi lokasi tidak pernah aktif otomatis: [RadarState.enabled] selalu mulai dari OFF.
 */
class RadarController(app: Application, private val scope: CoroutineScope) {

    private val appCtx: Context = app.applicationContext
    private val prefs = appCtx.getSharedPreferences("myturing_radar", Context.MODE_PRIVATE)
    private val sync = RoomLocationSync(object : RoomLocationSync.Callback {
        override fun onFriends(friends: List<Friend>) = onInternetFriends(friends)
        override fun onConnection(connected: Boolean) = onInternetConnection(connected)
        override fun onError(message: String) = onInternetError()
    })

    private val _state: MutableStateFlow<RadarState>
    val state: StateFlow<RadarState>

    @Volatile private var latest: Location? = null
    private var loopJob: Job? = null
    private var internetFriends: List<Friend> = emptyList()
    private var disconnectedJob: Job? = null
    private val lastTouchAt = HashMap<String, Long>()

    // Status kirim terakhir (kebijakan kirim Mode Internet)
    private var lastSentLoc: Location? = null
    private var lastSentAt = 0L          // SystemClock.elapsedRealtime()
    @Volatile private var lastOfflineSentAt = 0L // idem, khusus kirim Mode Offline
    private var lastSentSpeedMs = 0f
    private var lastSentSos = false

    init {
        RiderProfile.init(appCtx)
        _state = MutableStateFlow(
            RadarState(
                mode = loadMode(),
                roomCode = RiderProfile.room.value,
                displayName = RiderProfile.name.value,
                colorArgb = RiderProfile.color.value,
                serverConfigured = sync.isConfigured
            )
        )
        state = _state.asStateFlow()

        scope.launch { RadarHub.offlineFriends.collect { publishFriends() } }
        scope.launch { RadarHub.linkActive.collect { link -> _state.update { it.copy(p2pLinkActive = link) } } }

        // Posisi sendiri dari LocationHub (fix radar: akurasi <= 100 m, speed + bearing sudah lengkap)
        scope.launch {
            LocationHub.state.map { it.radarFix }.filterNotNull().distinctUntilChanged().collect(::onOwnLocation)
        }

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

    /** Fix radar baru dari [LocationHub]. Mode Internet: kirim segera bila kebijakan mengizinkan (tanpa siklus). */
    private fun onOwnLocation(loc: Location) {
        latest = loc
        val s = _state.value
        if (s.enabled && s.mode == RadarMode.INTERNET) onInternetFix(loc, timerTick = false)
        else if (s.enabled && s.mode == RadarMode.OFFLINE_P2P) {
            // Bergerak: kirim tiap fix baru agar rider lain melihat gerakan ~1 dtk, bukan 3 dtk
            val now = SystemClock.elapsedRealtime()
            val speed = if (loc.hasSpeed()) loc.speed else null
            if (OfflineSendPolicy.shouldSendOnFix(now, lastOfflineSentAt, speed) && RadarHub.sendOffline(loc.toFix())) {
                lastOfflineSentAt = now
            }
        }
    }

    /** Hapus jejak di server dan hentikan semua pekerjaan (dipanggil saat ViewModel dibuang). */
    fun shutdown() {
        loopJob?.cancel()
        disconnectedJob?.cancel()
        leaveRoom()
    }

    // ---------------------------------------------------------------- loop kirim/terima

    private fun restartLoop() {
        loopJob?.cancel()
        val s = _state.value
        if (!s.enabled) return
        when (s.mode) {
            RadarMode.OFFLINE_P2P -> loopJob = scope.launch { offlineLoop() }
            RadarMode.INTERNET -> startInternet(s.roomCode)
        }
    }

    private suspend fun CoroutineScope.offlineLoop() {
        while (isActive) {
            val now = SystemClock.elapsedRealtime()
            if (OfflineSendPolicy.shouldSendOnHeartbeat(now, lastOfflineSentAt)) {
                latest?.let { if (RadarHub.sendOffline(it.toFix())) lastOfflineSentAt = now }
            }
            delay(RadarConfig.OFFLINE_SEND_INTERVAL_MS)
        }
    }

    /** Pasang listener realtime untuk [room] lalu jalankan pemeriksa detak (tanpa polling jaringan). */
    private fun startInternet(room: String) {
        if (!sync.isConfigured) {
            _state.update { it.copy(error = appCtx.getString(R.string.radar_server_missing)) }
            return
        }
        resetSendState()
        if (!sync.join(room, RiderProfile.riderId)) {
            _state.update { it.copy(error = appCtx.getString(R.string.radar_net_error)) }
            return
        }
        // Detak: saat diam (atau GPS berhenti) tetap kirim tiap 15 dtk agar teman melihat kita online.
        loopJob = scope.launch {
            while (isActive) {
                delay(HEARTBEAT_CHECK_MS)
                latest?.let { onInternetFix(it, timerTick = true) }
            }
        }
    }

    /**
     * Kebijakan kirim posisi (Mode Internet). Dipanggil untuk SETIAP fix baru ([timerTick] = false) dan tiap detik
     * oleh pemeriksa detak ([timerTick] = true, hanya mengurus detak/SOS saat tidak ada fix baru).
     *
     *  - fix pertama / SOS baru dinyalakan-dimatikan : seketika (mengabaikan jeda minimal)
     *  - jeda minimal antar-kirim                    : 1,5 dtk
     *  - bergeser >= 5 m dari posisi terkirim        : kirim
     *  - kecepatan berubah >= 1 m/s (mis. berhenti)  : kirim, agar penerima tidak terus memperkirakan gerak
     *  - bergerak (>= 0,8 m/s) dan >= 3 dtk          : kirim
     *  - SOS aktif dan >= 3 dtk                      : kirim
     *  - diam: detak tiap 15 dtk
     */
    private fun onInternetFix(loc: Location, timerTick: Boolean) {
        if (!sync.isJoined) return
        val now = SystemClock.elapsedRealtime()
        val since = now - lastSentAt
        val sos = _state.value.sosActive
        val prev = lastSentLoc

        val reason: String? = when {
            prev == null -> "pertama"
            sos != lastSentSos -> "sos"
            since < RadarConfig.INTERNET_SEND_MIN_GAP_MS -> null
            since >= RadarConfig.INTERNET_HEARTBEAT_MS -> "detak"
            timerTick && sos && since >= RadarConfig.INTERNET_SEND_INTERVAL_MS -> "sos-berkala"
            timerTick -> null // posisi lama: jangan dianggap bergerak
            loc.distanceTo(prev) >= RadarConfig.INTERNET_MOVE_THRESHOLD_M -> "gerak>=5m"
            abs(loc.speed - lastSentSpeedMs) >= RadarConfig.INTERNET_SPEED_STEP_MS -> "kecepatan-berubah"
            sos && since >= RadarConfig.INTERNET_SEND_INTERVAL_MS -> "sos-berkala"
            loc.speed >= RadarConfig.MOVING_SPEED_MS && since >= RadarConfig.INTERNET_SEND_INTERVAL_MS -> "interval-3dtk"
            else -> null
        }
        if (reason == null) return
        sendInternet(loc, reason)
    }

    private fun sendInternet(loc: Location, reason: String) {
        val fix = loc.toFix()
        Log.d(LocationHub.TAG, "kirim ($reason): speed=${"%.1f".format(fix.speedMs)} m/s bearing=${fix.bearing.toInt()}")
        if (sync.push(fix)) {
            lastSentLoc = loc
            lastSentAt = SystemClock.elapsedRealtime()
            lastSentSpeedMs = fix.speedMs
            lastSentSos = fix.sos
        }
    }

    private fun resetSendState() {
        lastSentLoc = null
        lastSentAt = 0L
        lastSentSpeedMs = 0f
        lastSentSos = false
    }

    /** Teman dari ChildEventListener: perbarui daftar dan publikasikan SEGERA. */
    private fun onInternetFriends(friends: List<Friend>) {
        val st = _state.value
        if (!st.enabled || st.mode != RadarMode.INTERNET) return // sisa event setelah dimatikan
        internetFriends = friends
        val nowMs = System.currentTimeMillis()
        friends.forEach { f ->
            val id = f.id.removePrefix("net:")
            val last = lastTouchAt[id] ?: 0L
            if (nowMs - last < TOUCH_THROTTLE_MS) return@forEach // hindari tulis Room tiap fix
            lastTouchAt[id] = nowMs
            if (nowMs - f.updatedAt < FriendStatus.ONLINE_MS) FriendRepository.onPaired(id, f.name, f.color, f.updatedAt)
            FriendRepository.touchSeen(id, f.updatedAt)
        }
        publishFriends(syncedAt = nowMs)
    }

    private fun onInternetError() {
        _state.update { it.copy(error = appCtx.getString(R.string.radar_net_error)) }
    }

    private fun onInternetConnection(connected: Boolean) {
        disconnectedJob?.cancel()
        if (connected) {
            _state.update { it.copy(error = null) }
            // Sudah tersambung (kembali): kirim posisi terakhir segera
            latest?.let { sendInternet(it, "tersambung") }
        } else {
            // Beri jeda: status "belum tersambung" sesaat saat startup bukan kesalahan
            disconnectedJob = scope.launch {
                delay(DISCONNECT_GRACE_MS)
                _state.update { it.copy(error = appCtx.getString(R.string.radar_net_error)) }
            }
        }
    }

    /** Kirim profil/posisi sekarang (tanpa menunggu fix berikutnya) setelah nama/warna/SOS diganti. */
    private fun pushNow() {
        val s = _state.value
        val loc = latest ?: return
        if (!s.enabled) return
        when (s.mode) {
            RadarMode.OFFLINE_P2P -> RadarHub.sendOffline(loc.toFix())
            RadarMode.INTERNET -> if (sync.isJoined) sendInternet(loc, "segera")
        }
    }

    // ---------------------------------------------------------------- util

    private fun publishFriends(syncedAt: Long? = null) {
        val now = System.currentTimeMillis()
        val s = _state.value
        val list = when {
            !s.enabled -> emptyList()
            s.mode == RadarMode.OFFLINE_P2P ->
                RadarHub.offlineFriends.value.values.filter { now - it.updatedAt < RadarConfig.STALE_OFFLINE_MS }
            else -> internetFriends.filter { now - it.updatedAt < RadarConfig.STALE_INTERNET_MS }
        }
        val sorted = list.sortedBy { it.name.lowercase() }
        RadarHub.setInternetFriends(if (s.enabled && s.mode == RadarMode.INTERNET) sorted else emptyList())
        _state.update { st ->
            val base = if (syncedAt != null) st.copy(lastSyncMs = syncedAt) else st
            if (base.friends == sorted) base else base.copy(friends = sorted)
        }
    }

    private fun leaveRoom() {
        disconnectedJob?.cancel()
        sync.leave() // lepas listener, batalkan onDisconnect, hapus node sendiri
        resetSendState()
        lastTouchAt.clear()
    }

    /**
     * Fix radar sudah dilengkapi speed/bearing oleh LocationTracker. Bila fix sudah basi (GPS berhenti/diam lama,
     * hanya detak yang mengirim ulang), kecepatan dipaksa 0 supaya penerima tidak memperkirakan gerak palsu.
     */
    private fun Location.toFix(): RadarFix {
        val ageMs = (SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos) / 1_000_000L
        val fresh = ageMs <= STALE_FIX_MS
        return RadarFix(
            lat = latitude,
            lon = longitude,
            bearing = if (hasBearing()) bearing else -1f,
            speedMs = if (hasSpeed() && fresh) speed else 0f,
            timeMs = System.currentTimeMillis(),
            name = RiderProfile.name.value,
            color = RiderProfile.color.value,
            sos = _state.value.sosActive
        )
    }

    private fun loadMode(): RadarMode =
        runCatching { RadarMode.valueOf(prefs.getString(KEY_MODE, null) ?: "") }
            .getOrDefault(RadarMode.OFFLINE_P2P)

    private companion object {
        const val KEY_MODE = "mode"
        const val HEARTBEAT_CHECK_MS = 1_000L
        const val DISCONNECT_GRACE_MS = 4_000L
        const val TOUCH_THROTTLE_MS = 10_000L
        const val STALE_FIX_MS = 3_000L
    }
}
