package com.turing.rider.audio

/** Format audio interkom: PCM 16-bit mono 16 kHz, frame 20 ms. */
object AudioConfig {
    const val SAMPLE_RATE = 16_000
    const val FRAME_MS = 20
    const val FRAME_SAMPLES = SAMPLE_RATE * FRAME_MS / 1000 // 320 sampel
    const val FRAME_BYTES = FRAME_SAMPLES * 2               // 640 byte per frame
}

/**
 * Penguatan volume suara rider di atas batas normal lewat LoudnessEnhancer.
 * Slider 0..300% dipetakan linear ke 0..+24 dB: 300% = 2400 milli-bel, 1% = 8 milli-bel.
 */
object BoostScale {
    const val MAX_PERCENT = 300
    const val DEFAULT_PERCENT = 25          // setara +2 dB, awal yang aman
    const val MILLIBEL_PER_PERCENT = 8      // 300% x 8 = 2400 mB = +24 dB
    const val WARN_ABOVE_PERCENT = 200      // di atas ini suara mulai bisa pecah

    fun toMillibel(percent: Int): Int = percent.coerceIn(0, MAX_PERCENT) * MILLIBEL_PER_PERCENT
    fun toDb(percent: Int): Float = toMillibel(percent) / 100f
}

/** Efek hardware yang benar-benar aktif (tergantung perangkat). */
data class EffectStatus(
    val echoCanceler: Boolean = false,
    val noiseSuppressor: Boolean = false,
    val loudnessEnhancer: Boolean = false
)
