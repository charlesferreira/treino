package dev.charlesferreira.treino.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ExerciseEntity::class,
        WorkoutEntity::class,
        WorkoutItemEntity::class,
        SessionEntity::class,
        SetEntryEntity::class,
        TimeEntryEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class TreinoDatabase : RoomDatabase() {
    abstract fun exerciseDao(): ExerciseDao
    abstract fun workoutDao(): WorkoutDao
    abstract fun sessionDao(): SessionDao
    abstract fun entryDao(): EntryDao

    companion object {
        const val FILE_NAME = "treino.db"

        fun open(context: Context): TreinoDatabase =
            Room.databaseBuilder(context.applicationContext, TreinoDatabase::class.java, FILE_NAME)
                .addMigrations(MIGRATION_1_2)
                .build()

        /** 2: the exercise's time unit (minutes or seconds); everything before stays in minutes. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `exercise` ADD COLUMN `time_unit` TEXT NOT NULL DEFAULT 'min'")
            }
        }

        /** For tests. */
        fun inMemory(context: Context): TreinoDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, TreinoDatabase::class.java).build()
    }
}
