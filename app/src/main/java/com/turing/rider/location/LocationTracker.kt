package com.turing.rider.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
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
import kotlin.math.roundToInt

/**
 * Pelacak GPS berbasis FusedLocationProviderClient.
 * Semua callback berjalan di main thread, sehingga [points] aman dibaca dari UI.
 */
class LocationTracker(context: Context) {

    private val appContext = context.applicationContext
    private val client = LocationServices.getFusedLocationProviderClient(appContext)

    private val _state = MutableStateFlow(TrackingState())
    val state: StateFlow<TrackingState> = _state.asStateFlow()

    /** Titik jalur perjalanan. Hanya diakses dari main thread. */
    val points = mutableListOf<GeoPoint>()

    private var last: Location? = null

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
            _state.update { it.copy(isTracking = true) }
            true
        } catch (e: SecurityException) {
            false
        }
    }

    fun stop() {
        if (!_state.value.isTracking) return
        client.removeLocationUpdates(callback)
        last = null // hindari lonjakan jarak saat dilanjutkan
        _state.update { it.copy(isTracking = false, speedKmh = 0) }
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
        // Abaikan fix yang kurang akurat
        if (!loc.hasAccuracy() || loc.accuracy > MAX_ACCURACY_M) return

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
                lastLocation = loc
            )
        }
    }

    private companion object {
        const val MAX_ACCURACY_M = 30f
        const val MIN_MOVING_SPEED_MS = 0.8f   // ~2,9 km/jam; di bawah ini dianggap diam
        const val MIN_STEP_M = 1.5f
        const val MAX_STEP_M = 2_000f
        const val MAX_POINTS = 10_000
    }
}
