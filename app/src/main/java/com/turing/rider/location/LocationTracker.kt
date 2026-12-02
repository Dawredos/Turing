package com.turing.rider.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.osmdroid.util.GeoPoint
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pelacak GPS berbasis FusedLocationProviderClient.
 * Semua callback berjalan di main thread, sehingga [points] aman dibaca dari UI.
 *
 * Kini dimiliki oleh [LocationHub] (bukan MapViewModel), jadi hidup selama [com.turing.rider.service.LocationService].
 * Dua jalur data dari tiap fix:
 *  - trip/speedometer (akurasi <= [MAX_ACCURACY_M]) -> [TrackingState.lastLocation], perilaku LAMA.
 *  - radar (akurasi <= [RADAR_MAX_ACCURACY_M]) -> [TrackingState.radarFix], dengan speed/bearing yang dilengkapi.
 */
class LocationTracker(context: Context) {

    private val appContext = context.applicationContext
    private val client = LocationServices.getFusedLocationProviderClient(appContext)

    private val _state = MutableStateFlow(TrackingState())
    val state: StateFlow<TrackingState> = _state.asStateFlow()

    /** Titik jalur perjalanan. Hanya diakses dari main thread. */
    val points = mutableListOf<GeoPoint>()

    private var last: Location? = null

    // Jalur radar
    private var lastRadarRaw: Location? = null
    private var lastRadarBearing = -1f

    private val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000L)
        .setMinUpdateIntervalMillis(500L)
        .setWaitForAccurateLocation(false)
        .build()

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.locations.forEach(::onLocation)
        }
    }

    fun hasFinePermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** @return true jika pelacakan berjalan. */
    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (_state.value.isTracking) return true
        if (!hasFinePermission()) return false
        return try {
            client.requestLocationUpdates(request, callback, Looper.getMainLooper())
            last = null
            lastRadarRaw = null
            lastRadarBearing = -1f
            _state.update { it.copy(isTracking = true) }
            Log.i(LocationHub.TAG, "tracker: mulai (interval 1 dtk, akurasi tinggi)")
            true
        } catch (e: SecurityException) {
            Log.w(LocationHub.TAG, "tracker: gagal mulai, izin ditolak", e)
            false
        }
    }

    fun stop() {
        if (!_state.value.isTracking) return
        client.removeLocationUpdates(callback)
        last = null // hindari lonjakan jarak saat dilanjutkan
        lastRadarRaw = null
        lastRadarBearing = -1f
        _state.update { it.copy(isTracking = false, speedKmh = 0) }
        Log.i(LocationHub.TAG, "tracker: berhenti, callback dilepas")
    }

    fun resetTrip() {
        points.clear()
        _state.update {
            it.copy(tripMeters = 0f, maxSpeedKmh = 0, pointCount = 0, tripId = it.tripId + 1)
        }
    }

    /** Satu kali ambil lokasi terakhir (tanpa memulai pelacakan) untuk memusatkan peta. */
    @SuppressLint("MissingPermission")
    fun fetchLastKnown(onResult: (Location?) -> Unit) {
        val granted = hasFinePermission() || ContextCompat.checkSelfPermission(
            appContext, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            onResult(null)
            return
        }
        client.lastLocation
            .addOnSuccessListener { onResult(it) }
            .addOnFailureListener { onResult(null) }
    }

    private fun onLocation(loc: Location) {
        Log.d(
            LocationHub.TAG,
            "fix diterima: acc=${if (loc.hasAccuracy()) "%.0f".format(loc.accuracy) else "-"} m, " +
                "speed=${if (loc.hasSpeed()) "%.1f".format(loc.speed) else "-"} m/s, " +
                "bearing=${if (loc.hasBearing()) "%.0f".format(loc.bearing) else "-"}"
        )

        // Jalur radar lebih dulu: menerima fix sampai 100 m dan melengkapi speed/bearing
        val radar = buildRadarFix(loc)

        // Jalur trip/speedometer: abaikan fix yang kurang akurat (perilaku lama), tetapi BERI LOG
        if (!loc.hasAccuracy() || loc.accuracy > MAX_ACCURACY_M) {
            Log.d(
                LocationHub.TAG,
                "fix dilewati untuk trip/speedometer: akurasi ${if (loc.hasAccuracy()) loc.accuracy else -1f} m > $MAX_ACCURACY_M m"
            )
            if (radar != null) _state.update { it.copy(radarFix = radar) }
            return
        }

        val prev = last
        val speedMs = when {
            loc.hasSpeed() -> loc.speed
            prev != null -> {
                val dt = (loc.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1e9f
                if (dt > 0f) prev.distanceTo(loc) / dt else 0f
            }
            else -> 0f
        }
        val moving = speedMs >= MIN_MOVING_SPEED_MS

        var trip = _state.value.tripMeters
        if (points.isEmpty()) {
            points.add(GeoPoint(loc.latitude, loc.longitude))
        } else if (prev != null && moving) {
            val d = prev.distanceTo(loc)
            if (d in MIN_STEP_M..MAX_STEP_M) {
                trip += d
                if (points.size < MAX_POINTS) points.add(GeoPoint(loc.latitude, loc.longitude))
            }
        }
        last = loc

        val kmh = if (moving) (speedMs * 3.6f).roundToInt() else 0
        _state.update {
            it.copy(
                speedKmh = kmh,
                maxSpeedKmh = maxOf(it.maxSpeedKmh, kmh),
                tripMeters = trip,
                pointCount = points.size,
                lastLocation = loc,
                radarFix = radar ?: it.radarFix
            )
        }
    }

    /**
     * Salinan fix untuk radar dengan speed + bearing terisi.
     *  - speed: dari GPS; bila tidak ada, jarak / selisih elapsedRealtimeNanos terhadap fix radar sebelumnya.
     *  - bearing: dari GPS; bila tidak ada, arah dari dua titik (jika sudah bergeser cukup jauh), atau arah terakhir.
     * @return null (dengan log) bila akurasi lebih buruk dari [RADAR_MAX_ACCURACY_M].
     */
    private fun buildRadarFix(loc: Location): Location? {
        if (!loc.hasAccuracy() || loc.accuracy > RADAR_MAX_ACCURACY_M) {
            Log.w(
                LocationHub.TAG,
                "fix dibuang untuk radar: akurasi ${if (loc.hasAccuracy()) loc.accuracy else -1f} m > $RADAR_MAX_ACCURACY_M m"
            )
            return null
        }
        val prev = lastRadarRaw
        val dist = prev?.distanceTo(loc) ?: 0f
        val dt = if (prev != null) (loc.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1e9f else 0f

        val out = Location(loc)
        if (!loc.hasSpeed()) {
            var v = 0f
            if (prev != null && dt > MIN_DT_S) {
                val noise = NOISE_FACTOR * (prev.accuracy + loc.accuracy) // gerak di dalam derau GPS = diam
                if (dist > noise) v = min(dist / dt, MAX_DERIVED_SPEED_MS)
            }
            out.speed = v
        }
        if (!loc.hasBearing()) {
            val b = when {
                prev != null && dist >= MIN_BEARING_DIST_M -> (prev.bearingTo(loc) + 360f) % 360f
                lastRadarBearing >= 0f -> lastRadarBearing
                else -> -1f
            }
            if (b >= 0f) out.bearing = b
        }
        if (out.hasBearing()) lastRadarBearing = out.bearing
        lastRadarRaw = loc
        return out
    }

    private companion object {
        const val MAX_ACCURACY_M = 30f          // HANYA untuk jarak trip/speedometer
        const val RADAR_MAX_ACCURACY_M = 100f   // radar menerima fix lebih kasar
        const val MIN_MOVING_SPEED_MS = 0.8f   // ~2,9 km/jam; di bawah ini dianggap diam
        const val MIN_STEP_M = 1.5f
        const val MAX_STEP_M = 2_000f
        const val MAX_POINTS = 10_000

        const val MIN_DT_S = 0.2f
        const val NOISE_FACTOR = 0.2f
        const val MAX_DERIVED_SPEED_MS = 70f    // 252 km/jam; di atas ini pasti derau
        const val MIN_BEARING_DIST_M = 3f
    }
}
