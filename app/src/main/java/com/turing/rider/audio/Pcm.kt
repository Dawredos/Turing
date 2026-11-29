package com.turing.rider.audio

import kotlin.math.sqrt

/** Utilitas PCM 16-bit little-endian. */
internal object Pcm {

    fun bytesToShorts(src: ByteArray, offset: Int, out: ShortArray) {
        for (i in out.indices) {
            val lo = src[offset + 2 * i].toInt() and 0xFF
            val hi = src[offset + 2 * i + 1].toInt()
            out[i] = ((hi shl 8) or lo).toShort()
        }
    }

    fun shortsToBytes(src: ShortArray): ByteArray {
        val out = ByteArray(src.size * 2)
        for (i in src.indices) {
            val v = src[i].toInt()
            out[2 * i] = (v and 0xFF).toByte()
            out[2 * i + 1] = (v shr 8).toByte()
        }
        return out
    }

    fun rms(src: ShortArray): Int {
        var sum = 0L
        for (s in src) sum += s.toLong() * s
        return sqrt(sum.toDouble() / src.size).toInt()
    }
}
