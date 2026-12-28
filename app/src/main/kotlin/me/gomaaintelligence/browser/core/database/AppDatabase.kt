package me.gomaaintelligence.browser.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.TypeConverters
import me.gomaaintelligence.browser.core.model.AIService
import me.gomaaintelligence.browser.core.model.Session

/**
 * Room SQLite database for Monzoma Browser identities.
 * Houses persistence for [AIService] definitions and containerized [Session] metadata.
 */
@Database(
    entities = [
        AIService::class,
        Session::class
    ],
    version = 3,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun serviceDao(): ServiceDao
    abstract fun sessionDao(): SessionDao

    companion object {
        private const val DATABASE_NAME = "monzoma_browser.db"

        /** v1 -> v2: identity organisation + per-identity route columns. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN isPinned INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE sessions ADD COLUMN isArchived INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE sessions ADD COLUMN groupName TEXT")
                db.execSQL("ALTER TABLE sessions ADD COLUMN routeKind TEXT NOT NULL DEFAULT 'DIRECT'")
                db.execSQL("ALTER TABLE sessions ADD COLUMN routeCountry TEXT")
                db.execSQL("ALTER TABLE sessions ADD COLUMN routeEpoch INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v2 -> v3: gallery photo per identity. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN avatarPhotoPath TEXT")
            }
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
