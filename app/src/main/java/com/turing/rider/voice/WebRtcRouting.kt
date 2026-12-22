package com.turing.rider.voice

import android.media.AudioDeviceInfo
import android.media.AudioRecord
import android.media.AudioTrack
import android.util.Log
import com.turing.rider.audio.RouteSink
import org.webrtc.audio.JavaAudioDeviceModule

/**
 * Menghubungkan pilihan Input/Output Device ([com.turing.rider.audio.AudioRouting]) ke audio device module WebRTC,
 * sehingga mode Internet memakai perangkat yang sama dengan Nearby/Hotspot.
 *
 *  - Input : `JavaAudioDeviceModule.setPreferredInputDevice` (API publik WebRTC). WebRTC mengingat pilihan ini dan
 *            menerapkannya lagi tiap kali AudioRecord dibuat ulang.
 *  - Output: WebRTC TIDAK menyediakan API publik. `AudioTrack` internalnya diambil lewat refleksi
 *            (`audioOutput` publik -> field bertipe AudioTrack) lalu diberi `setPreferredDevice`. Field dicari menurut
 *            TIPE, bukan nama, agar tahan beda versi fork. WebRTC membuat AudioTrack baru tiap playout dimulai ulang,
 *            maka [reapplyIfTrackChanged] dipanggil berkala dan menerapkan ulang pada track baru.
 * Bila refleksi gagal, [supportsOutput] = false dan UI memberi tahu bahwa output Internet mengikuti sistem.
 */
internal class WebRtcRouting(private val adm: JavaAudioDeviceModule) : RouteSink {
    private companion object { const val TAG = "WebRtcRouting" }

    private val inputHolder: Any? = publicField("audioInput")
    private val outputHolder: Any? = publicField("audioOutput")

    @Volatile private var wantedOut: AudioDeviceInfo? = null
    @Volatile private var lastTrack: AudioTrack? = null
    @Volatile override var supportsOutput: Boolean = outputHolder != null
        private set

    private fun publicField(name: String): Any? = try {
        JavaAudioDeviceModule::class.java.getField(name).get(adm)
    } catch (t: Throwable) {
        Log.w(TAG, "field $name tidak ditemukan: $t"); null
    }

    /** Ambil objek bertipe [type] dari field mana pun di [holder] (nama field bisa beda antar versi). */
    private fun <T : Any> inner(holder: Any?, type: Class<T>): T? {
        holder ?: return null
        return try {
            var c: Class<*>? = holder.javaClass
            while (c != null) {
                for (f in c.declaredFields) {
                    if (type.isAssignableFrom(f.type)) {
                        f.isAccessible = true
                        @Suppress("UNCHECKED_CAST")
                        return f.get(holder) as T?
                    }
                }
                c = c.superclass
            }
            null
        } catch (t: Throwable) { null }
    }

    private fun currentTrack(): AudioTrack? = inner(outputHolder, AudioTrack::class.java)
    private fun currentRecord(): AudioRecord? = inner(inputHolder, AudioRecord::class.java)

    override fun setInput(device: AudioDeviceInfo?): Boolean {
        // 1) API publik
        try {
            JavaAudioDeviceModule::class.java.getMethod("setPreferredInputDevice", AudioDeviceInfo::class.java).invoke(adm, device)
            return true
        } catch (t: Throwable) { Log.w(TAG, "setPreferredInputDevice tidak tersedia: $t") }
        // 2) cadangan: langsung ke AudioRecord yang sedang berjalan
        return try { currentRecord()?.setPreferredDevice(device) ?: false } catch (t: Throwable) { false }
    }

    override fun setOutput(device: AudioDeviceInfo?): Boolean {
        wantedOut = device
        return applyOutputNow()
    }

    private fun applyOutputNow(): Boolean {
        val t = currentTrack()
        if (t == null) {
            // Track belum dibuat (playout belum mulai) - diterapkan oleh reapplyIfTrackChanged saat sudah ada.
            if (outputHolder == null) supportsOutput = false
            return false
        }
        lastTrack = t
        return try { t.setPreferredDevice(wantedOut) } catch (e: Throwable) { Log.w(TAG, "setPreferredDevice output gagal: $e"); false }
    }

    /** Panggil berkala (±1 dtk) dari thread kerja WebRTC. */
    fun reapplyIfTrackChanged() {
        val t = currentTrack() ?: return
        if (t !== lastTrack) {
            Log.i(TAG, "AudioTrack WebRTC baru, terapkan ulang output=${wantedOut?.id}")
            applyOutputNow()
        }
    }

    override fun routedInput(): AudioDeviceInfo? = try { currentRecord()?.routedDevice } catch (_: Throwable) { null }
    override fun routedOutput(): AudioDeviceInfo? = try { currentTrack()?.routedDevice } catch (_: Throwable) { null }
}
