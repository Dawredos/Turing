package com.turing.rider.ui.map

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.location.Location
import android.view.animation.LinearInterpolator
import com.turing.rider.radar.Friend
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Gerak halus satu marker teman (satu instance per teman, disimpan di MapFragment: id -> FriendMotion).
 *
 * Tiap fix baru:
 *  1. Animator lama dibatalkan.
 *  2. Marker digeser dari posisi TAMPIL saat ini ke fix baru, durasi = selisih waktu antar-fix, dibatasi
 *     [MIN_ANIM_MS]..[MAX_ANIM_MS] (tanpa lompatan).
 *  3. Bila fix berikutnya belum datang, marker diteruskan dengan dead reckoning (kecepatan + arah terakhir)
 *     paling lama [MAX_DEAD_RECKON_MS], lalu berhenti (tidak melayang tanpa batas).
 *  4. Lompatan > [JUMP_M] langsung pindah tanpa animasi.
 *
 * Satu ValueAnimator menampung tahap 2 dan 3 (nilainya = milidetik berjalan). Semua dipanggil dari main thread.
 */
class FriendMotion(
    private val marker: Marker,
    private val mapView: MapView,
    /** Dipanggil tiap frame animasi dengan posisi tampil (untuk kartu detail teman). */
    private val onFrame: () -> Unit
) {
    var shownLat = 0.0
        private set
    var shownLon = 0.0
        private set

    private var hasFix = false
    private var fixUpdatedAt = 0L
    private var fixLat = 0.0
    private var fixLon = 0.0
    private var animator: ValueAnimator? = null
    private val point = GeoPoint(0.0, 0.0)
    private val out = FloatArray(1)

    /**
     * @param online teman online; hanya teman online yang diperkirakan geraknya (dead reckoning).
     * @return true bila [f] adalah fix baru dan sudah diterapkan.
     */
    fun onFix(f: Friend, online: Boolean): Boolean {
        if (hasFix && f.updatedAt == fixUpdatedAt && f.lat == fixLat && f.lon == fixLon) return false

        val hadFix = hasFix
        val prevAt = fixUpdatedAt
        cancel()
        hasFix = true
        fixUpdatedAt = f.updatedAt
        fixLat = f.lat
        fixLon = f.lon

        if (!hadFix || !ValueAnimator.areAnimatorsEnabled()) {
            show(f.lat, f.lon)
            return true
        }

        Location.distanceBetween(shownLat, shownLon, f.lat, f.lon, out)
        val jumpM = out[0]
        val speedMs = f.speedKmh / 3.6
        val bearing = f.bearing
        val canExtrapolate = online && speedMs >= MIN_DEAD_RECKON_SPEED_MS && bearing >= 0f

        val animateMs: Long
        if (jumpM > JUMP_M || jumpM < MIN_MOVE_M) {
            show(f.lat, f.lon) // lompatan jauh / tidak bergerak: pindah langsung
            animateMs = 0L
        } else {
            val gap = if (f.updatedAt > prevAt) f.updatedAt - prevAt else DEFAULT_GAP_MS
            animateMs = gap.coerceIn(MIN_ANIM_MS, MAX_ANIM_MS)
        }
        val drMs = if (canExtrapolate) MAX_DEAD_RECKON_MS else 0L
        val total = animateMs + drMs
        if (total <= 0L) return true

        val fromLat = shownLat
        val fromLon = shownLon
        val toLat = f.lat
        val toLon = f.lon
        animator = ValueAnimator.ofFloat(0f, total.toFloat()).apply {
            duration = total
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                val t = va.animatedValue as Float
                if (animateMs > 0L && t <= animateMs) {
                    val k = (t / animateMs).toDouble()
                    show(fromLat + (toLat - fromLat) * k, fromLon + (toLon - fromLon) * k)
                } else {
                    val meters = speedMs * (t - animateMs) / 1000.0
                    val (la, lo) = destination(toLat, toLon, bearing.toDouble(), meters)
                    show(la, lo)
                }
                mapView.postInvalidateOnAnimation()
                onFrame()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator === animation) animator = null
                }
            })
            start()
        }
        return true
    }

    /** Batalkan animasi (fix baru tiba, teman dihapus, atau view dihancurkan). Marker tetap di posisi tampil. */
    fun cancel() {
        animator?.let {
            animator = null
            it.cancel()
        }
    }

    private fun show(lat: Double, lon: Double) {
        shownLat = lat
        shownLon = lon
        point.setCoords(lat, lon)
        marker.position = point
    }

    private fun destination(lat: Double, lon: Double, bearingDeg: Double, meters: Double): Pair<Double, Double> {
        val d = meters / EARTH_RADIUS_M
        val brg = Math.toRadians(bearingDeg)
        val p1 = Math.toRadians(lat)
        val l1 = Math.toRadians(lon)
        val p2 = asin(sin(p1) * cos(d) + cos(p1) * sin(d) * cos(brg))
        val l2 = l1 + atan2(sin(brg) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
        return Math.toDegrees(p2) to ((Math.toDegrees(l2) + 540.0) % 360.0 - 180.0)
    }

    companion object {
        const val MIN_ANIM_MS = 800L
        const val MAX_ANIM_MS = 3_000L
        const val MAX_DEAD_RECKON_MS = 8_000L
        const val JUMP_M = 500f
        private const val MIN_MOVE_M = 0.5f
        private const val DEFAULT_GAP_MS = 1_500L
        private const val MIN_DEAD_RECKON_SPEED_MS = 1.0 // ~3,6 km/jam
        private const val EARTH_RADIUS_M = 6_371_000.0
    }
}
