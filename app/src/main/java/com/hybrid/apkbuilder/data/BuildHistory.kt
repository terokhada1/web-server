package com.hybrid.apkbuilder.data

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "build_history")
data class BuildRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectName: String,
    val projectPath: String,
    val task: String,
    val module: String?,
    val engine: String,
    val success: Boolean,
    val exitCode: Int,
    val durationMs: Long,
    val artifactCount: Int,
    val errorSummary: String?,
    val timestamp: Long = System.currentTimeMillis(),
)

@Dao
interface BuildHistoryDao {
    @Query("SELECT * FROM build_history ORDER BY timestamp DESC LIMIT :limit")
    fun recent(limit: Int = 50): Flow<List<BuildRecord>>

    @Insert
    suspend fun insert(record: BuildRecord): Long

    @Query("DELETE FROM build_history WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM build_history")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM build_history")
    suspend fun count(): Int
}

@Database(entities = [BuildRecord::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun buildHistory(): BuildHistoryDao

    companion object {
        @Volatile private var instance: AppDatabase? = null
        fun get(ctx: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(ctx, AppDatabase::class.java, "hab.db")
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }
    }
}
