package com.turing.rider.location

import android.content.Context
import android.location.Location
import android.util.Log
import com.turing.rider.service.LocationService
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.osmdroid.util.GeoPoint

/**
 * Pemilik tunggal [LocationTracker], hidup selama proses (bukan selama layar/ViewModel).
 * MapViewModel dan RadarController hanya MENGUMPULKAN [state]; mereka tidak membuat/menghentikan GPS sendiri.
 *
 * [start] menyalakan GPS lalu [LocationService] (foreground service bertipe `location`) supaya pembaruan
 * lokasi dan pengiriman posisi tetap jalan saat layar mati / aplikasi di latar belakang.
 * [stop] mematikan keduanya. Semua fungsi dipanggil dari main thread.
 */
object LocationHub {

    /** Tag log diagnostik: fix diterima, kirim ke Firebase, terima dari teman (+latensi). */
    const val TAG = "MyTuring-Loc"

    private var appContext: Context? = null
    private var trackerRef: LocationTracker? = null

    private val tracker: LocationTracker
        get() = checkNotNull(trackerRef) { "LocationHub.init() belum dipanggil" }

    private val _stopAllRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emisi saat pengguna menekan "Hentikan" di notifikasi: UI/ViewModel ikut mematikan radar. */
    val stopAllRequests: SharedFlow<Unit> = _stopAllRequests.asSharedFlow()

    /** Aman dipanggil berulang (TuringApp dan MapViewModel). */
    @Synchronized
    fun init(context: Context) {
        if (trackerRef != null) return
        val app = context.applicationContext
        appContext = app
        trackerRef = LocationTracker(app)
    }

    val state: StateFlow<TrackingState> get() = tracker.state

    /** Titik jalur perjalanan; hanya dibaca dari main thread. */
    val points: List<GeoPoint> get() = tracker.points

    fun hasFinePermission(): Boolean = tracker.hasFinePermission()

    /**
     * Nyalakan GPS dan service foreground.
     * Jika service gagal dijalankan (mis. dibatasi sistem), GPS tetap jalan dalam mode layar menyala.
     * @return true jika pelacakan berjalan.
     */
    fun start(): Boolean {
        if (!tracker.start()) return false
        val ctx = appContext
        if (ctx != null && !LocationService.start(ctx)) {
            Log.w(TAG, "LocationService tidak bisa dijalankan; GPS hanya aktif selama aplikasi di depan")
        }
        return true
    }

    /** Matikan GPS dan lepas callback lokasi. [LocationService] mengamati state ini lalu berhenti sendiri + menghapus notifikasi. */
    fun stop() {
        tracker.stop()
    }

    /** Dari tombol "Hentikan" di notifikasi: matikan GPS dan beri tahu ViewModel agar radar ikut mati. */
    fun requestStopAll() {
        stop()
        _stopAllRequests.tryEmit(Unit)
    }

    fun resetTrip() = tracker.resetTrip()

    fun fetchLastKnown(onResult: (Location?) -> Unit) = tracker.fetchLastKnown(onResult)
}
