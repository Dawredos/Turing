package com.turing.rider.ui.map

import android.app.Application
import android.location.Location
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.turing.rider.R
import com.turing.rider.data.TrackCodec
import com.turing.rider.data.TripEntity
import com.turing.rider.data.TuringDatabase
import com.turing.rider.location.LocationHub
import com.turing.rider.location.TrackingState
import com.turing.rider.navigation.NavState
import com.turing.rider.navigation.NavStatus
import com.turing.rider.navigation.NominatimClient
import com.turing.rider.navigation.OsrmClient
import com.turing.rider.navigation.RouteResult
import com.turing.rider.navigation.RouteTracker
import com.turing.rider.navigation.SearchUi
import com.turing.rider.radar.RadarController
import com.turing.rider.radar.RadarMode
import com.turing.rider.service.IntercomStateHolder
import com.turing.rider.service.IntercomStatus
import com.turing.rider.service.IntercomTransport
import com.turing.rider.weather.RainMonitor
import com.turing.rider.radar.RadarState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.osmdroid.util.GeoPoint
import kotlin.coroutines.resume
import kotlin.math.max

class MapViewModel(private val app: Application) : AndroidViewModel(app) {

    // GPS dimiliki LocationHub (hidup selama LocationService), bukan ViewModel ini. Harus siap sebelum 'state' di bawah.
    init {
        LocationHub.init(app)
    }

    // ---- log perjalanan (Profil) ----
    private val tripDao = TuringDatabase.get(app).tripDao()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO) // tetap hidup saat onCleared()
    private var tripStartMs = 0L
    private var trackedMs = 0L
    private var tripDest = ""
    private var segStartMs = 0L // elapsedRealtime segmen pelacakan aktif; 0 = berhenti

    val state: StateFlow<TrackingState> = LocationHub.state
    val points: List<GeoPoint> get() = LocationHub.points

    // ---- Radar rombongan ----
    private val radarController = RadarController(app, viewModelScope)
    val radar: StateFlow<RadarState> = radarController.state

    fun radarSetEnabled(on: Boolean) = radarController.setEnabled(on)
    fun radarSetInternetMode(on: Boolean) = radarController.setInternetMode(on)
    fun radarSetSos(on: Boolean) = radarController.setSos(on)

    // ---- Navigasi ----
    private val _nav = MutableStateFlow(NavState())
    val nav: StateFlow<NavState> = _nav.asStateFlow()

    private val _search = MutableStateFlow(SearchUi())
    val search: StateFlow<SearchUi> = _search.asStateFlow()

    private var routeTracker: RouteTracker? = null

    /** Peringatan hujan di rute; kirim ke rombongan hanya bila rider sedang di mode Internet (radar atau interkom). */
    private val rain = RainMonitor(app, viewModelScope) {
        val r = radar.value
        val i = IntercomStateHolder.state.value
        (r.enabled && r.mode == RadarMode.INTERNET) ||
            (i.status != IntercomStatus.OFF && i.transport == IntercomTransport.INTERNET)
    }
    private var navJob: Job? = null
    private var searchJob: Job? = null
    private var navStartId = 0
    private var routeAvgSpeed = 8.0   // m/s, dari rute OSRM
    private var speedEma = 0.0        // m/s, kecepatan rata-rata halus rider
    private var offRouteHits = 0
    private var lastRerouteAt = 0L

    init {
        viewModelScope.launch {
            state.map { it.lastLocation }.filterNotNull().distinctUntilChanged().collect(::onLocation)
        }
        // Ingat nama tujuan navigasi untuk log perjalanan (template)
        viewModelScope.launch {
            nav.collect { if (it.destinationName.isNotBlank()) tripDest = it.destinationName }
        }
        // GPS berhenti dari mana pun (termasuk tombol "Hentikan" di notifikasi): tutup segmen + simpan perjalanan
        viewModelScope.launch {
            state.map { it.isTracking }.distinctUntilChanged().collect { tracking ->
                if (!tracking) {
                    closeSegment()
                    saveTrip()
                }
            }
        }
        // Tombol "Hentikan" di notifikasi: radar ikut dimatikan
        viewModelScope.launch {
            LocationHub.stopAllRequests.collect { radarController.setEnabled(false) }
        }
    }

    fun start(): Boolean {
        val ok = LocationHub.start()
        if (ok && segStartMs == 0L) {
            segStartMs = SystemClock.elapsedRealtime()
            if (tripStartMs == 0L) tripStartMs = System.currentTimeMillis()
        }
        return ok
    }

    fun stop() {
        LocationHub.stop()
        closeSegment()
        saveTrip()
    }

    fun resetTrip() {
        closeSegment()
        saveTrip()
        LocationHub.resetTrip()
        tripStartMs = 0L
        trackedMs = 0L
        tripDest = ""
        if (state.value.isTracking) {
            segStartMs = SystemClock.elapsedRealtime()
            tripStartMs = System.currentTimeMillis()
        }
    }

    private fun closeSegment() {
        if (segStartMs != 0L) {
            trackedMs += SystemClock.elapsedRealtime() - segStartMs
            segStartMs = 0L
        }
    }

    private fun saveTrip() {
        val s = state.value
        if (tripStartMs == 0L || s.tripMeters < MIN_TRIP_M) return
        val pts = try { points.map { it.latitude to it.longitude } } catch (e: Exception) { emptyList() }
        val startMs = tripStartMs
        val endMs = System.currentTimeMillis()
        val dest = tripDest
        val tracked = trackedMs
        ioScope.launch {
            val t = TripEntity(startMs, endMs, s.tripMeters, s.maxSpeedKmh, tracked, TrackCodec.encode(pts), dest)
            tripDao.upsert(t); com.turing.rider.account.AccountManager.markDirty() } // id = waktu mulai, jadi simpan berulang hanya memperbarui
    }
    fun fetchLastKnown(onResult: (Location?) -> Unit) = LocationHub.fetchLastKnown(onResult)

    // ---------------------------------------------------------------- pencarian tujuan

    fun search(query: String) {
        val q = query.trim()
        if (q.length < 3) {
            _search.value = SearchUi(visible = true, message = app.getString(R.string.search_too_short))
            return
        }
        searchJob?.cancel()
        _search.value = SearchUi(visible = true, loading = true)
        searchJob = viewModelScope.launch {
            try {
                val near = state.value.lastLocation?.let { GeoPoint(it.latitude, it.longitude) }
                val results = withContext(Dispatchers.IO) { NominatimClient.search(q, near) }
                _search.value = SearchUi(
                    visible = true,
                    results = results,
                    message = if (results.isEmpty()) app.getString(R.string.search_not_found) else null
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _search.value = SearchUi(visible = true, message = app.getString(R.string.search_error))
            }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        _search.value = SearchUi()
    }

    // ---------------------------------------------------------------- navigasi

    fun navigateTo(dest: GeoPoint, name: String) {
        navJob?.cancel()
        val startId = ++navStartId
        routeTracker = null
        rain.reset()
        _nav.value = NavState(status = NavStatus.LOADING, destination = dest, destinationName = name, startId = startId)

        navJob = viewModelScope.launch {
            val origin = awaitOrigin()
            if (origin == null) {
                failNav(R.string.nav_error_no_location)
                return@launch
            }
            val route = fetchRoute(origin, dest, silent = false) ?: return@launch
            activate(route, dest, name, startId)
        }
    }

    fun stopNavigation() {
        navJob?.cancel()
        routeTracker = null
        rain.reset()
        offRouteHits = 0
        _nav.value = NavState()
    }

    /** UI memanggil ini setelah menampilkan pesan galat. */
    fun consumeNavError() {
        if (_nav.value.status == NavStatus.ERROR) _nav.value = NavState()
    }

    private fun onLocation(loc: Location) {
        // Radar mengumpulkan fix-nya sendiri dari LocationHub; di sini hanya navigasi
        updateNavProgress(loc)
    }

    private fun activate(route: RouteResult, dest: GeoPoint, name: String, startId: Int) {
        routeTracker = RouteTracker(route.points)
        routeAvgSpeed = route.distanceMeters / max(route.durationSeconds, 1.0)
        offRouteHits = 0
        val now = System.currentTimeMillis()
        _nav.update {
            NavState(
                status = NavStatus.ACTIVE,
                destination = dest,
                destinationName = name,
                route = route.points,
                routeVersion = it.routeVersion + 1,
                startId = startId,
                remainingMeters = route.distanceMeters,
                remainingSeconds = route.durationSeconds,
                etaMillis = now + (route.durationSeconds * 1000).toLong()
            )
        }
        state.value.lastLocation?.let(::updateNavProgress)
    }

    private fun updateNavProgress(loc: Location) {
        val nav = _nav.value
        if (nav.status != NavStatus.ACTIVE) return
        val rt = routeTracker ?: return

        val progress = rt.progress(loc.latitude, loc.longitude)

        // ETA dinamis: gabungan kecepatan rider saat ini dan kecepatan rata-rata rute
        val v = if (loc.hasSpeed()) loc.speed.toDouble() else 0.0
        if (v > 1.5) speedEma = if (speedEma == 0.0) v else speedEma * 0.8 + v * 0.2
        val effective = if (speedEma > 3.0) 0.5 * speedEma + 0.5 * routeAvgSpeed else routeAvgSpeed
        val remainingSec = progress.remainingMeters / max(effective, 2.0)
        val now = System.currentTimeMillis()

        if (progress.remainingMeters <= ARRIVE_METERS) {
            _nav.update {
                it.copy(status = NavStatus.ARRIVED, remainingMeters = 0.0, remainingSeconds = 0.0, etaMillis = now)
            }
            return
        }

        _nav.update {
            it.copy(
                remainingMeters = progress.remainingMeters,
                remainingSeconds = remainingSec,
                etaMillis = now + (remainingSec * 1000).toLong()
            )
        }

        rain.onProgress(rt, progress.remainingMeters, speedEma)

        // Keluar jalur beberapa kali berturut-turut -> hitung ulang rute dari posisi sekarang
        if (progress.offRouteMeters > OFF_ROUTE_METERS) offRouteHits++ else offRouteHits = 0
        val sinceReroute = SystemClock.elapsedRealtime() - lastRerouteAt
        if (offRouteHits >= OFF_ROUTE_HITS && sinceReroute > REROUTE_COOLDOWN_MS && !nav.rerouting) {
            reroute(loc, nav)
        }
    }

    private fun reroute(loc: Location, nav: NavState) {
        val dest = nav.destination ?: return
        lastRerouteAt = SystemClock.elapsedRealtime()
        _nav.update { it.copy(rerouting = true) }
        navJob?.cancel()
        navJob = viewModelScope.launch {
            val route = fetchRoute(GeoPoint(loc.latitude, loc.longitude), dest, silent = true)
            if (route != null) {
                activate(route, dest, nav.destinationName, nav.startId)
            } else {
                _nav.update { it.copy(rerouting = false) } // gagal: tetap pakai rute lama
            }
        }
    }

    /** @return null jika gagal; bila [silent] false, status navigasi menjadi ERROR dengan pesan. */
    private suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, silent: Boolean): RouteResult? =
        try {
            withContext(Dispatchers.IO) { OsrmClient.route(from, to) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!silent) {
                failNav(
                    if (e.message?.contains("NoRoute", ignoreCase = true) == true) R.string.nav_error_no_route
                    else R.string.nav_error_network
                )
            }
            null
        }

    private fun failNav(messageRes: Int) {
        routeTracker = null
        _nav.value = NavState(status = NavStatus.ERROR, message = app.getString(messageRes))
    }

    /** Titik awal rute: posisi GPS terkini, lalu lokasi terakhir yang diketahui, lalu tunggu fix pertama (maks 8 dtk). */
    private suspend fun awaitOrigin(): GeoPoint? {
        state.value.lastLocation?.let { return GeoPoint(it.latitude, it.longitude) }

        val lastKnown = suspendCancellableCoroutine<Location?> { cont ->
            LocationHub.fetchLastKnown { if (cont.isActive) cont.resume(it) }
        }
        if (lastKnown != null) return GeoPoint(lastKnown.latitude, lastKnown.longitude)

        val fix = withTimeoutOrNull(8_000L) {
            state.map { it.lastLocation }.filterNotNull().first()
        }
        return fix?.let { GeoPoint(it.latitude, it.longitude) }
    }

    override fun onCleared() {
        closeSegment()
        saveTrip()
        LocationHub.stop()
        radarController.shutdown()
    }

    private companion object {
        const val MIN_TRIP_M = 100f
        const val ARRIVE_METERS = 25.0
        const val OFF_ROUTE_METERS = 60.0
        const val OFF_ROUTE_HITS = 3
        const val REROUTE_COOLDOWN_MS = 15_000L
    }
}
