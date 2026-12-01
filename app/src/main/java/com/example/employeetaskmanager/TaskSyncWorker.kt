package com.example.employeetaskmanager

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

class TaskSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): ListenableWorker.Result {
        Log.d(TAG, "Starting TaskSyncWorker execution")

        val database = AppDatabase.getDatabase(applicationContext)
        val taskDao = database.taskDao()
        val apiClient = TaskSyncApiClient()

        var hasTransientFailure = false

        try {
            // Step 1: Recover interrupted SYNCING tasks back to PENDING
            val recoveredCount = taskDao.recoverInterruptedSyncs()
            if (recoveredCount > 0) {
                Log.d(TAG, "Recovered $recoveredCount interrupted tasks to PENDING state")
            }

            // Step 2: Fetch pending tasks ordered by update time
            val pendingTasks = taskDao.getPendingSyncTasks()
            if (pendingTasks.isEmpty()) {
                Log.d(TAG, "No pending tasks found for sync")
                return ListenableWorker.Result.success()
            }

            Log.d(TAG, "Found ${pendingTasks.size} pending tasks to synchronize")

            for (task in pendingTasks) {
                // Step 3: Transition PENDING -> SYNCING with revision safeguard
                val transitionCount = taskDao.markTaskSyncing(task.clientId, task.revision)
                if (transitionCount == 0) {
                    Log.d(TAG, "Task revision changed concurrently; skipping task ${task.clientId}")
                    continue
                }

                // Step 4: Execute sync request
                val syncResult = apiClient.syncTask(task)

                syncResult.fold(
                    onSuccess = {
                        val syncedCount = taskDao.markTaskSynced(task.clientId, task.revision)
                        if (syncedCount > 0) {
                            Log.d(TAG, "Task ${task.clientId} successfully marked SYNCED")
                        } else {
                            Log.d(TAG, "Task ${task.clientId} revision bumped locally during sync; retained state")
                        }
                    },
                    onFailure = { exception ->
                        when (exception) {
                            is TaskSyncException.Permanent -> {
                                Log.e(TAG, "Permanent sync failure for task ${task.clientId}: ${exception.message}")
                                taskDao.markTaskSyncFailed(task.clientId, task.revision)
                            }
                            else -> {
                                Log.w(TAG, "Transient sync failure for task ${task.clientId}: ${exception.message}")
                                taskDao.markTaskPending(task.clientId, task.revision)
                                hasTransientFailure = true
                            }
                        }
                    }
                )
            }

            return if (hasTransientFailure) {
                Log.w(TAG, "TaskSyncWorker completed with transient failures; requesting retry")
                ListenableWorker.Result.retry()
            } else {
                Log.d(TAG, "TaskSyncWorker completed all task synchronizations successfully")
                ListenableWorker.Result.success()
            }
        } catch (cancelled: CancellationException) {
            Log.d(TAG, "TaskSyncWorker execution cancelled")
            throw cancelled
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error in TaskSyncWorker: ${e.message}")
            return ListenableWorker.Result.retry()
        }
    }

    companion object {
        private const val TAG = "TaskSyncWorker"
        const val UNIQUE_WORK_NAME = "task_sync_work"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val workRequest = OneTimeWorkRequestBuilder<TaskSyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    30,
                    TimeUnit.SECONDS
                )
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                workRequest
            )
        }
    }
}
