package com.turing.rider.customtrip

import android.content.Context
import com.turing.rider.data.TripEntity

/** Pemetaan hasil perencana ke entitas database. */
fun PlannedTrip.toEntity() = TripEntity(
    id = id, endTime = endTime, distanceM = distanceM, maxSpeedKmh = maxSpeedKmh,
    durationMs = durationMs, track = track, dest = dest
)

/**
 * Data tambahan perjalanan kustom (titik berhenti, rata-rata kecepatan, dll.) yang dikunci dengan id perjalanan.
 * Disimpan di SharedPreferences terpisah, BUKAN di database: tidak ada perubahan skema Room, jadi riwayat perjalanan
 * yang sudah ada tidak berisiko.
 */
object CustomTripStore {
    private const val PREFS = "custom_trips"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun save(ctx: Context, tripId: Long, extras: TripExtras) {
        prefs(ctx).edit().putString("t$tripId", extras.serialize()).apply()
    }

    /** null = perjalanan ini bukan perjalanan kustom. */
    fun load(ctx: Context, tripId: Long): TripExtras? =
        prefs(ctx).getString("t$tripId", null)?.let { TripExtras.parse(it) }

    fun delete(ctx: Context, tripId: Long) {
        prefs(ctx).edit().remove("t$tripId").apply()
    }
}
