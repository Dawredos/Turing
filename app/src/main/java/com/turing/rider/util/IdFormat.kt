package com.turing.rider.util

import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Format angka & waktu gaya Indonesia: 12.345 km, 14.35 */
object IdFormat {
    private val locale: Locale = Locale.forLanguageTag("id-ID")

    /** 1234 m -> "1,2 km" */
    fun distanceKm(meters: Float): String = String.format(locale, "%.1f km", meters / 1000f)

    /** Jarak navigasi: di bawah 1 km tampil dalam meter ("350 m"), selebihnya "12,4 km". */
    fun distanceAuto(meters: Double): String =
        if (meters < 1000.0) {
            String.format(locale, "%d m", ((meters / 10.0).roundToInt() * 10))
        } else {
            String.format(locale, "%.1f km", meters / 1000.0)
        }

    fun km(value: Int): String = "${NumberFormat.getIntegerInstance(locale).format(value)} km"

    /** Jam tiba, mis. "14.35" */
    fun clock(millis: Long): String = SimpleDateFormat("HH.mm", locale).format(Date(millis))

    /** Jam lengkap dengan detik, mis. "14.35.20" (untuk "terakhir terlihat"). */
    fun clockSeconds(millis: Long): String = SimpleDateFormat("HH.mm.ss", locale).format(Date(millis))
}
