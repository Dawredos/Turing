package com.turing.rider.audio

import java.util.concurrent.ConcurrentHashMap

/**
 * Mencampur audio dari banyak rider. Tiap rider punya jitter buffer ADAPTIF:
 *
 *  - mulai diputar setelah [INITIAL_TARGET] frame (60 ms) terkumpul
 *  - jika antrean habis saat sedang diputar (underrun = suara putus), target dinaikkan 1 frame (maks 160 ms)
 *  - jika 10 detik berjalan mulus, target diturunkan 1 frame (min 40 ms) -> latensi sekecil jaringan mengizinkan
 *  - jika antrean menumpuk melebihi target + [CATCH_UP_SLACK], frame lama dibuang agar suara tidak makin tertinggal
 *
 * Jaringan stabil (P2P) berakhir di ±40 ms; jaringan seluler yang bergejolak otomatis naik ke 100-160 ms
 * tanpa putus-putus.
 */
internal class PeerMixer {

    private class Stream {
        val queue = ArrayDeque<ShortArray>()
        var primed = false
        var target = INITIAL_TARGET
        var smoothFrames = 0
    }

    private val streams = ConcurrentHashMap<String, Stream>()
    private val acc = IntArray(AudioConfig.FRAME_SAMPLES) // hanya dipakai thread playback

    fun push(peerId: String, frame: ShortArray) {
        val s = streams.getOrPut(peerId) { Stream() }
        synchronized(s) {
            s.queue.addLast(frame)
            // Batas keras: jangan simpan lebih dari target + slack + 2 (jaga memori & latensi)
            while (s.queue.size > s.target + CATCH_UP_SLACK + 2) s.queue.removeFirst()
        }
    }

    fun remove(peerId: String) {
        streams.remove(peerId)
    }

    fun clear() = streams.clear()

    /** Mengisi [out] dengan campuran satu frame (senyap jika tidak ada suara). @return jumlah rider aktif. */
    fun mixInto(out: ShortArray): Int {
        acc.fill(0)
        var active = 0
        for (s in streams.values) {
            val frame: ShortArray? = synchronized(s) {
                if (!s.primed && s.queue.size >= s.target) s.primed = true
                if (!s.primed) {
                    null
                } else {
                    val f = s.queue.removeFirstOrNull()
                    if (f == null) {
                        // Underrun: isi ulang dulu dan perbesar buffer supaya tidak terulang
                        s.primed = false
                        s.smoothFrames = 0
                        if (s.target < MAX_TARGET) s.target++
                    } else {
                        s.smoothFrames++
                        if (s.smoothFrames >= SMOOTH_FRAMES_TO_SHRINK && s.target > MIN_TARGET) {
                            s.target--
                            s.smoothFrames = 0
                        }
                        // Kejar ketertinggalan: buang frame tertua bila antrean terlalu panjang
                        while (s.queue.size > s.target + CATCH_UP_SLACK) s.queue.removeFirst()
                    }
                    f
                }
            }
            if (frame != null) {
                active++
                for (i in acc.indices) acc[i] += frame[i].toInt()
            }
        }
        for (i in out.indices) {
            out[i] = acc[i].coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return active
    }

    private companion object {
        const val MIN_TARGET = 2                 // 40 ms
        const val INITIAL_TARGET = 3             // 60 ms
        const val MAX_TARGET = 8                 // 160 ms
        const val CATCH_UP_SLACK = 2             // toleransi sebelum frame lama dibuang
        const val SMOOTH_FRAMES_TO_SHRINK = 500  // 10 detik tanpa underrun
    }
}
