package com.mobiletracer.app.storage

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "lab_progress")
data class LabProgressEntity(
    @PrimaryKey val labId: String,
    val bestPercent: Int,
    val isCompleted: Boolean,
    val attempts: Int,
    val lastOpenedMs: Long,
    val completedAtMs: Long?
)

@Entity(tableName = "autosave_snapshots")
data class AutoSaveSnapshotEntity(
    @PrimaryKey val slotId: String = "latest",
    val labId: String?,
    val labName: String,
    val savedAtMs: Long,
    val mtrBase64: String
)

@Dao
interface LabProgressDao {
    @Query("SELECT * FROM lab_progress")
    fun observeAllProgress(): Flow<List<LabProgressEntity>>

    @Query("SELECT * FROM lab_progress WHERE labId = :labId LIMIT 1")
    suspend fun getProgress(labId: String): LabProgressEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProgress(entity: LabProgressEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveAutoSnapshot(snapshot: AutoSaveSnapshotEntity)

    @Query("SELECT * FROM autosave_snapshots WHERE slotId = 'latest' LIMIT 1")
    suspend fun getLatestAutoSnapshot(): AutoSaveSnapshotEntity?
}

@Database(
    entities = [LabProgressEntity::class, AutoSaveSnapshotEntity::class],
    version = 1,
    exportSchema = false
)
abstract class MobileTracerDatabase : RoomDatabase() {
    abstract fun labProgressDao(): LabProgressDao

    companion object {
        @Volatile
        private var INSTANCE: MobileTracerDatabase? = null

        fun getInstance(context: Context): MobileTracerDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    MobileTracerDatabase::class.java,
                    "mobile_tracer.db"
                ).fallbackToDestructiveMigration().build().also { INSTANCE = it }
            }
        }
    }
}
