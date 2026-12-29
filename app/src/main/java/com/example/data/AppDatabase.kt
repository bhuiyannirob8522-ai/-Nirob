package com.example.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "task_sessions")
data class TaskSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val command: String,
    val status: String = TaskStatus.RUNNING.name,
    val summary: String = "",
    val stepCount: Int = 0,
    val startedAtMs: Long = System.currentTimeMillis(),
    val finishedAtMs: Long? = null
)

@Entity(
    tableName = "action_steps",
    foreignKeys = [
        ForeignKey(
            entity = TaskSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("sessionId")]
)
data class ActionStepEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val stepNumber: Int,
    val actionType: String,
    val targetSummary: String,
    val reasoning: String,
    val outcome: String,
    val riskStatus: String = "SAFE",
    val timestampMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "quick_routines")
data class QuickRoutineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val titleEn: String,
    val titleBn: String,
    val prompt: String,
    val category: String = "SYSTEM",
    val iconKey: String = "bolt",
    val lastRunAtMs: Long? = null
)

data class SessionWithSteps(
    @Embedded val session: TaskSessionEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "sessionId"
    )
    val steps: List<ActionStepEntity>
)

@Dao
interface TaskLogDao {
    @Transaction
    @Query("SELECT * FROM task_sessions ORDER BY startedAtMs DESC")
    fun observeSessionsWithSteps(): Flow<List<SessionWithSteps>>

    @Insert
    suspend fun insertSession(session: TaskSessionEntity): Long

    @Query(
        "UPDATE task_sessions SET status = :status, summary = :summary, stepCount = :stepCount, finishedAtMs = :finishedAtMs WHERE id = :sessionId"
    )
    suspend fun updateSessionStatus(
        sessionId: Long,
        status: String,
        summary: String,
        stepCount: Int,
        finishedAtMs: Long
    )

    @Query("UPDATE task_sessions SET stepCount = :stepCount WHERE id = :sessionId")
    suspend fun updateStepCount(sessionId: Long, stepCount: Int)

    @Insert
    suspend fun insertStep(step: ActionStepEntity)

    @Query("DELETE FROM task_sessions WHERE id = :sessionId")
    suspend fun deleteSession(sessionId: Long)

    @Query("DELETE FROM task_sessions")
    suspend fun clearAllSessions()
}

@Dao
interface RoutineDao {
    @Query("SELECT * FROM quick_routines ORDER BY id ASC")
    fun observeRoutines(): Flow<List<QuickRoutineEntity>>

    @Query("SELECT COUNT(*) FROM quick_routines")
    suspend fun countRoutines(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRoutine(routine: QuickRoutineEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(routines: List<QuickRoutineEntity>)

    @Update
    suspend fun updateRoutine(routine: QuickRoutineEntity)

    @Query("UPDATE quick_routines SET lastRunAtMs = :timestamp WHERE id = :id")
    suspend fun markRun(id: Long, timestamp: Long)

    @Query("DELETE FROM quick_routines WHERE id = :id")
    suspend fun deleteRoutine(id: Long)
}

@Database(
    entities = [
        TaskSessionEntity::class,
        ActionStepEntity::class,
        QuickRoutineEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun taskLogDao(): TaskLogDao
    abstract fun routineDao(): RoutineDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "niyontron_db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
