package com.turing.rider.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [MotorcycleEntity::class, FriendEntity::class, ChatMessageEntity::class, TripEntity::class],
    version = 3,
    exportSchema = true
)
abstract class TuringDatabase : RoomDatabase() {

    abstract fun maintenanceDao(): MaintenanceDao
    abstract fun friendDao(): FriendDao
    abstract fun chatDao(): ChatDao
    abstract fun tripDao(): TripDao

    companion object {
        @Volatile
        private var instance: TuringDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `friends` (`rider_id` TEXT NOT NULL, `callsign` TEXT NOT NULL, `color` INTEGER NOT NULL, `last_connected` INTEGER NOT NULL, `last_seen` INTEGER NOT NULL, `trip_count` INTEGER NOT NULL, PRIMARY KEY(`rider_id`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `chat_messages` (`id` TEXT NOT NULL, `friend_id` TEXT NOT NULL, `text` TEXT NOT NULL, `outgoing` INTEGER NOT NULL, `timestamp` INTEGER NOT NULL, `status` INTEGER NOT NULL, `is_read` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_messages_friend_id` ON `chat_messages` (`friend_id`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `trips` (`id` INTEGER NOT NULL, `end_time` INTEGER NOT NULL, `distance_m` REAL NOT NULL, `max_speed_kmh` INTEGER NOT NULL, `duration_ms` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `track` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `trips` ADD COLUMN `dest` TEXT NOT NULL DEFAULT ''")
            }
        }

        fun get(context: Context): TuringDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    TuringDatabase::class.java,
                    "turing.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).build().also { instance = it }
            }
    }
}
