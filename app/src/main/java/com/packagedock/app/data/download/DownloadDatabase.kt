package com.packagedock.app.data.download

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
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "download_tasks")
data class DownloadTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceKey: String,
    val sourceKind: String,
    val url: String,
    val displayName: String,
    val expectedSizeBytes: Long?,
    val expectedSha256Hex: String?,
    val totalBytes: Long?,
    val downloadedBytes: Long,
    val phase: String,
    val actualSha256Hex: String? = null,
    val artifactId: String? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val cloudReferenceJson: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

@Dao
interface DownloadTaskDao {
    @Query("SELECT * FROM download_tasks ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks WHERE phase = 'PAUSED'")
    suspend fun getPaused(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE phase = 'QUEUED' ORDER BY createdAt ASC LIMIT :limit")
    suspend fun getQueued(limit: Int): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE phase = 'FAILED' AND errorCode = :code ORDER BY createdAt ASC")
    suspend fun getFailedByCode(code: String): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE phase IN ('QUEUED','RUNNING','VERIFYING')")
    suspend fun getActive(): List<DownloadTaskEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: DownloadTaskEntity): Long

    @Query("UPDATE download_tasks SET phase = :phase, errorCode = :errorCode, errorMessage = :errorMessage, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updatePhase(id: Long, phase: String, errorCode: String? = null, errorMessage: String? = null, updatedAt: Long)


    @Query("UPDATE download_tasks SET phase = 'PAUSED', updatedAt = :now WHERE id = :id AND phase NOT IN ('COMPLETED','CANCELED','PAUSED')")
    suspend fun pauseIfActive(id: Long, now: Long): Int

    @Query("UPDATE download_tasks SET phase = 'CANCELED', updatedAt = :now WHERE id = :id AND phase NOT IN ('COMPLETED','CANCELED')")
    suspend fun cancelIfNotCompleted(id: Long, now: Long): Int

    @Query("UPDATE download_tasks SET phase = 'PAUSED', updatedAt = :now WHERE phase IN ('QUEUED','RUNNING','VERIFYING')")
    suspend fun markInterruptedAsPaused(now: Long)

    @Query("UPDATE download_tasks SET downloadedBytes = :downloadedBytes, totalBytes = :totalBytes, updatedAt = :now WHERE id = :id AND phase NOT IN ('COMPLETED','CANCELED')")
    suspend fun updateProgress(id: Long, downloadedBytes: Long, totalBytes: Long?, now: Long)

    @Query("UPDATE download_tasks SET phase = 'VERIFYING', downloadedBytes = :downloadedBytes, totalBytes = :totalBytes, updatedAt = :now WHERE id = :id AND phase NOT IN ('CANCELED')")
    suspend fun markVerifying(id: Long, downloadedBytes: Long, totalBytes: Long?, now: Long)

    @Query("UPDATE download_tasks SET phase = 'COMPLETED', downloadedBytes = :size, totalBytes = :size, actualSha256Hex = :sha256, artifactId = :artifactId, errorCode = NULL, errorMessage = NULL, updatedAt = :now WHERE id = :id AND phase != 'CANCELED'")
    suspend fun markCompleted(id: Long, size: Long, sha256: String, artifactId: String, now: Long): Int

    @Query("DELETE FROM download_tasks WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Database(entities = [DownloadTaskEntity::class], version = 2, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun downloadTaskDao(): DownloadTaskDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN cloudReferenceJson TEXT")
                db.execSQL("UPDATE download_tasks SET url = 'https://cloud.invalid/pending' WHERE sourceKind LIKE 'cloud:%'")
            }
        }

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "packagedock.db",
            ).addMigrations(MIGRATION_1_2).build().also { instance = it }
        }
    }
}
