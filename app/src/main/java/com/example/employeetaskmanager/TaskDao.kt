package com.example.employeetaskmanager

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TaskDao {

    @Query("SELECT * FROM tasks ORDER BY CASE priority WHEN 'High' THEN 1 WHEN 'Medium' THEN 2 WHEN 'Low' THEN 3 ELSE 4 END, isCompleted ASC, id DESC")
    fun getAllTasks(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE id = :taskId LIMIT 1")
    fun getTaskById(taskId: Long): Flow<TaskEntity?>

    @Query("SELECT * FROM tasks WHERE clientId = :clientId LIMIT 1")
    suspend fun getTaskByClientId(clientId: String): TaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTask(task: TaskEntity)

    @Query("UPDATE tasks SET isCompleted = :isCompleted, updatedAt = :updatedAt, syncState = :syncState, revision = revision + 1 WHERE id = :taskId AND isCompleted != :isCompleted")
    suspend fun updateTaskCompletion(
        taskId: Long,
        isCompleted: Boolean,
        updatedAt: Long = System.currentTimeMillis(),
        syncState: String = "PENDING"
    )

    @Query("UPDATE tasks SET title = :title, priority = :priority, isCompleted = :isCompleted, updatedAt = :updatedAt, syncState = 'PENDING', revision = revision + 1 WHERE id = :taskId")
    suspend fun updateTaskLocally(
        taskId: Long,
        title: String,
        priority: String,
        isCompleted: Boolean,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM tasks WHERE id = :taskId")
    suspend fun deleteTask(taskId: Long)

    // --- Sync Queue Queries ---

    @Query("SELECT * FROM tasks WHERE syncState = 'PENDING' ORDER BY updatedAt ASC")
    suspend fun getPendingSyncTasks(): List<TaskEntity>

    @Query("UPDATE tasks SET syncState = 'SYNCING' WHERE clientId = :clientId AND revision = :expectedRevision AND syncState = 'PENDING'")
    suspend fun markTaskSyncing(clientId: String, expectedRevision: Long): Int

    @Query("UPDATE tasks SET syncState = 'SYNCED' WHERE clientId = :clientId AND revision = :expectedRevision AND syncState = 'SYNCING'")
    suspend fun markTaskSynced(clientId: String, expectedRevision: Long): Int

    @Query("UPDATE tasks SET syncState = 'FAILED' WHERE clientId = :clientId AND revision = :expectedRevision AND syncState = 'SYNCING'")
    suspend fun markTaskSyncFailed(clientId: String, expectedRevision: Long): Int

    @Query("UPDATE tasks SET syncState = 'PENDING' WHERE clientId = :clientId AND revision = :expectedRevision AND syncState = 'SYNCING'")
    suspend fun markTaskPending(clientId: String, expectedRevision: Long): Int

    @Query("UPDATE tasks SET syncState = 'PENDING' WHERE syncState = 'SYNCING'")
    suspend fun recoverInterruptedSyncs(): Int
}
