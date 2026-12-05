package com.turing.rider.weather

import android.content.Context
import android.location.Location
import android.os.SystemClock
import android.util.Log
import com.turing.rider.R
import com.turing.rider.navigation.RouteTracker
import com.turing.rider.radar.RiderProfile
import com.turing.rider.social.GroupAlerts
import com.turing.rider.util.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Memantau hujan di depan rute selama navigasi aktif. Tiap [CHECK_MS] mengambil prakiraan Open-Meteo untuk
 * [SAMPLES] titik di rute di depan rider; bila hujan diperkirakan, tampilkan banner dan (jika [canBroadcast])
 * kirim ke rombongan. Peringatan berikutnya minimal [ALERT_GAP_MS] kemudian agar tidak mengganggu.
 */
class RainMonitor(
    private val app: Context,
    private val scope: CoroutineScope,
    private val canBroadcast: () -> Boolean
) {
    private var lastCheck = 0L
    private var lastAlert = 0L
    private var busy = false

    /** Dipanggil saat navigasi baru dimulai / berhenti. */
    fun reset() {
        lastCheck = 0L
        lastAlert = 0L
    }

    /**
     * Dipanggil tiap update lokasi saat navigasi ACTIVE.
     * [remainingM] = sisa jarak rute, [speedMs] = kecepatan rata-rata halus rider (0 bila belum bergerak).
     */
    fun onProgress(tracker: RouteTracker, remainingM: Double, speedMs: Double) {
        if (busy || !AppSettings.rainAlerts(app)) return
        val now = SystemClock.elapsedRealtime()
        if (lastCheck != 0L && now - lastCheck < CHECK_MS) return
        val speed = max(speedMs, MIN_SPEED_MS)
        val horizon = min(remainingM, speed * HORIZON_MIN * 60.0)
        if (horizon < 1_000.0) return // hampir sampai: tidak perlu
        lastCheck = now
        busy = true

        val along0 = tracker.totalMeters - remainingM
        val distances = (1..SAMPLES).map { horizon * it / SAMPLES }
        val pts = distances.map { tracker.pointAtAlong(along0 + it) }

        scope.launch {
            try {
                val forecast = withContext(Dispatchers.IO) { RainForecast.fetch(pts) }
                val rain = RainForecast.firstRain(forecast, distances, speed, System.currentTimeMillis() / 1000)
                if (rain != null && SystemClock.elapsedRealtime() - lastAlert > ALERT_GAP_MS) {
                    lastAlert = SystemClock.elapsedRealtime()
                    announce(rain)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "prakiraan hujan gagal: ${e.message}")

            } finally {
                busy = false
            }
        }
    }

    private fun announce(r: RainAhead) {
        val title = if (r.soon) app.getString(R.string.rain_title_soon)
        else app.getString(R.string.rain_title_fmt, r.roundedMinutes)
        val level = app.getString(
            when (r.level) { 2 -> R.string.rain_heavy; 1 -> R.string.rain_moderate; else -> R.string.rain_light }
        )
        val km = String.format(Locale.forLanguageTag("id-ID"), "%.0f", max(1.0, r.distanceM / 1000.0))
        GroupAlerts.postLocal(title, app.getString(R.string.rain_detail_fmt, km, level))
        if (canBroadcast()) GroupAlerts.send(title)
    }

    private companion object {
        const val TAG = "RainMonitor"
        const val CHECK_MS = 5 * 60_000L
        const val ALERT_GAP_MS = 15 * 60_000L
        const val SAMPLES = 6
        const val HORIZON_MIN = 45.0
        const val MIN_SPEED_MS = 6.0 // ~22 km/jam: dasar perkiraan ETA saat rider masih diam / pelan
    }
}
