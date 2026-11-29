package com.turing.rider.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "motorcycles")
data class MotorcycleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val brand: String,
    val model: String,
    val year: Int,
    val plate: String,
    @ColumnInfo(name = "odometer_km") val odometerKm: Int,
    @ColumnInfo(name = "last_oil_change_km") val lastOilChangeKm: Int,
    @ColumnInfo(name = "last_air_filter_km") val lastAirFilterKm: Int,
    @ColumnInfo(name = "oil_interval_km") val oilIntervalKm: Int = DEFAULT_OIL_INTERVAL_KM,
    @ColumnInfo(name = "air_filter_interval_km") val airFilterIntervalKm: Int = DEFAULT_AIR_FILTER_INTERVAL_KM,
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val DEFAULT_OIL_INTERVAL_KM = 2_000
        const val DEFAULT_AIR_FILTER_INTERVAL_KM = 8_000
    }
}
