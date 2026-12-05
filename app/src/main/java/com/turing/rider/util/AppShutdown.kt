package com.turing.rider.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import com.turing.rider.location.LocationHub
import com.turing.rider.music.MusicShare
import com.turing.rider.service.IntercomService
import com.turing.rider.service.IntercomStateHolder
import com.turing.rider.service.IntercomStatus
import com.turing.rider.service.MusicService
import com.turing.rider.service.MusicStateHolder

/**
 * Menghentikan SEMUA yang berjalan di latar belakang: pelacakan GPS + LocationService, interkom (P2P/WebRTC) dan
 * IntercomService, serta pemutar musik dan MusicService. Dipanggil dari dialog keluar di MainActivity.
 * Semua fungsi dipanggil dari main thread.
 */
object AppShutdown {

    private const val IDLE_TIMEOUT_MS = 2_500L
    private const val POLL_MS = 100L
    private const val SAVE_GRACE_MS = 500L // beri waktu penyimpanan perjalanan ke database sebelum proses dimatikan

    /** true bila ada pelacakan, interkom, atau musik yang masih aktif. */
    fun anythingRunning(): Boolean =
        LocationHub.state.value.isTracking ||
            IntercomStateHolder.state.value.status != IntercomStatus.OFF ||
            MusicStateHolder.state.value.active || MusicShare.standby

    /** Minta setiap bagian berhenti. Service menutup dirinya sendiri secara berurutan (tanpa memutus paksa). */
    fun stopAll(context: Context) {
        val app = context.applicationContext
        if (MusicStateHolder.state.value.active || MusicShare.standby) MusicService.stop(app)
        IntercomService.stop(app) // sudah melewati bila interkom OFF
        if (LocationHub.state.value.isTracking) LocationHub.requestStopAll() // GPS mati; radar ikut mati lewat MapViewModel
    }

    /**
     * Tunggu service selesai berhenti (maksimal [IDLE_TIMEOUT_MS]), lalu panggil [onIdle].
     * Memakai Handler main thread milik proses, jadi tetap berjalan walau Activity sudah selesai.
     */
    fun whenIdle(onIdle: () -> Unit) {
        val handler = Handler(Looper.getMainLooper())
        val deadline = SystemClock.elapsedRealtime() + IDLE_TIMEOUT_MS
        object : Runnable {
            override fun run() {
                if (!anythingRunning() || SystemClock.elapsedRealtime() >= deadline) onIdle()
                else handler.postDelayed(this, POLL_MS)
            }
        }.run()
    }

    /** Matikan proses aplikasi sepenuhnya (tidak ada yang tersisa di latar belakang). */
    fun killProcessSoon() {
        Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, SAVE_GRACE_MS)
    }
}
