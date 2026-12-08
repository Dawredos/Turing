package com.turing.rider.data

import kotlin.math.roundToInt

/** Pengodean jalur perjalanan ke teks ringkas (Encoded Polyline, presisi 5 desimal). */
object TrackCodec {
    const val MAX_POINTS = 300

    /** Kurangi titik secara merata (titik awal dan akhir dipertahankan) lalu encode. */
    fun encode(points: List<Pair<Double, Double>>): String {
        if (points.size < 2) return ""
        val pts = if (points.size <= MAX_POINTS) points else {
            val step = (points.size - 1).toDouble() / (MAX_POINTS - 1)
            List(MAX_POINTS) { points[(it * step).roundToInt().coerceIn(0, points.size - 1)] }
        }
        val sb = StringBuilder()
        var pLat = 0
        var pLon = 0
        for ((lat, lon) in pts) {
            val la = (lat * 1e5).roundToInt()
            val lo = (lon * 1e5).roundToInt()
            put(sb, la - pLat)
            put(sb, lo - pLon)
            pLat = la
            pLon = lo
        }
        return sb.toString()
    }

    fun decode(s: String): List<Pair<Double, Double>> {
        if (s.isEmpty()) return emptyList()
        val out = ArrayList<Pair<Double, Double>>()
        var i = 0
        var lat = 0
        var lon = 0
        try {
            while (i < s.length) {
                var shift = 0
                var r = 0
                var b: Int
                do { b = s[i++].code - 63; r = r or ((b and 0x1f) shl shift); shift += 5 } while (b >= 0x20)
                lat += if (r and 1 != 0) (r shr 1).inv() else r shr 1
                shift = 0
                r = 0
                do { b = s[i++].code - 63; r = r or ((b and 0x1f) shl shift); shift += 5 } while (b >= 0x20)
                lon += if (r and 1 != 0) (r shr 1).inv() else r shr 1
                out.add(lat / 1e5 to lon / 1e5)
            }
        } catch (e: IndexOutOfBoundsException) {
            // data terpotong: pakai titik yang sudah terbaca
        }
        return out
    }

    private fun put(sb: StringBuilder, v: Int) {
        var x = if (v < 0) (v shl 1).inv() else v shl 1
        while (x >= 0x20) {
            sb.append((((x and 0x1f) or 0x20) + 63).toChar())
            x = x shr 5
        }
        sb.append((x + 63).toChar())
    }
}
