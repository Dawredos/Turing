package com.turing.rider.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [MotorcycleEntity::class], version = 1, exportSchema = true)
abstract class TuringDatabase : RoomDatabase() {

    abstract fun maintenanceDao(): MaintenanceDao

    companion object {
        @Volatile
        private var instance: TuringDatabase? = null

        fun get(context: Context): TuringDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    TuringDatabase::class.java,
                    "turing.db"
                ).build().also { instance = it }
            }
    }
}
