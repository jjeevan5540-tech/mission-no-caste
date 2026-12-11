package com.vervenest.mnc.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        PostEntity::class,
        CommentEntity::class,
        UserSessionEntity::class
    ],
    version = 10,
    exportSchema = false
)
abstract class MissionDatabase : RoomDatabase() {

    abstract fun missionDao(): MissionDao

    companion object {
        @Volatile
        private var INSTANCE: MissionDatabase? = null

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                try {
                    db.execSQL("ALTER TABLE comments ADD COLUMN isLiked INTEGER NOT NULL DEFAULT 0")
                } catch (_: Exception) {
                    // Column already exists
                }
                try {
                    db.execSQL("ALTER TABLE user_session ADD COLUMN isAdmin INTEGER NOT NULL DEFAULT 0")
                } catch (_: Exception) {
                    // Column already exists
                }
            }
        }

        fun getDatabase(context: Context): MissionDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = try {
                    Room.databaseBuilder(
                        context.applicationContext,
                        MissionDatabase::class.java,
                        "mission_no_caste.db"
                    )
                    .addMigrations(MIGRATION_9_10)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                } catch (_: Exception) {
                    try {
                        context.applicationContext.deleteDatabase("mission_no_caste.db")
                    } catch (_: Exception) {}
                    Room.databaseBuilder(
                        context.applicationContext,
                        MissionDatabase::class.java,
                        "mission_no_caste.db"
                    )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                }
                INSTANCE = instance
                instance
            }
        }
    }
}
