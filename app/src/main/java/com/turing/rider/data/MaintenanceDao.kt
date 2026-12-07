package com.turing.rider.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface MaintenanceDao {

    @Query("SELECT * FROM motorcycles ORDER BY created_at DESC")
    fun observeAll(): Flow<List<MotorcycleEntity>>

    @Query("SELECT * FROM motorcycles")
    suspend fun list(): List<MotorcycleEntity>

    @Query("SELECT * FROM motorcycles WHERE id = :id")
    suspend fun getById(id: Long): MotorcycleEntity?

    @Insert
    suspend fun insert(motorcycle: MotorcycleEntity): Long

    @Update
    suspend fun update(motorcycle: MotorcycleEntity)

    @Delete
    suspend fun delete(motorcycle: MotorcycleEntity)

    @Query("UPDATE motorcycles SET odometer_km = :km WHERE id = :id")
    suspend fun updateOdometer(id: Long, km: Int)

    /** Dipakai Task 4 untuk menambah jarak hasil pelacakan GPS. */
    @Query("UPDATE motorcycles SET odometer_km = odometer_km + :deltaKm WHERE id = :id")
    suspend fun addToOdometer(id: Long, deltaKm: Int)

    @Query("UPDATE motorcycles SET last_oil_change_km = odometer_km WHERE id = :id")
    suspend fun markOilChanged(id: Long)

    @Query("UPDATE motorcycles SET last_air_filter_km = odometer_km WHERE id = :id")
    suspend fun markAirFilterChanged(id: Long)
}
