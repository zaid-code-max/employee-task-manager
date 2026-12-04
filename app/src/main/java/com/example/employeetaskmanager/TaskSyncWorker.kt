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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class TaskSyncWorker @JvmOverloads constructor(
    appContext: Context,
    workerParams: WorkerParameters,
    private val databaseProvider: (Context) -> AppDatabase = { AppDatabase.getDatabase(it) },
    private val apiClientProvider: () -> TaskSyncApiClient = { TaskSyncApiClient() }
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): ListenableWorker.Result = syncMutex.withLock { runSync() }

    private suspend fun runSync(): ListenableWorker.Result {
        Log.d(TAG, "Starting TaskSyncWorker execution")

        val database = databaseProvider(applicationContext)
        val taskDao = database.taskDao()
        val apiClient = apiClientProvider()

        var hasTransientFailure = false
        var activeTask: TaskEntity? = null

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
                activeTask = task
                // Step 3: Transition PENDING -> SYNCING with revision safeguard
                val transitionCount = taskDao.markTaskSyncing(task.clientId, task.revision)
                if (transitionCount == 0) {
                    Log.d(TAG, "Task revision changed concurrently; skipping task ${task.clientId}")
                    activeTask = null
                    continue
                }

                // Step 4: Execute sync request
                val syncResult = apiClient.syncTask(task)
                currentCoroutineContext().ensureActive()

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
                            is CancellationException -> throw exception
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
                activeTask = null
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
        } finally {
            activeTask?.let { task ->
                try {
                    restoreInterruptedSync(task, taskDao::markTaskPending)
                } catch (e: Exception) {
                    Log.e(TAG, "Sync cleanup failed", e)
                }
            }
        }
    }

    companion object {
        private const val TAG = "TaskSyncWorker"
        const val UNIQUE_WORK_NAME = "task_sync_work"

        private val syncMutex = Mutex()

        fun schedule(context: Context) {
            enqueue(context, ExistingWorkPolicy.APPEND_OR_REPLACE)
        }

        suspend fun refreshNow(context: Context): Boolean {
            if (!syncMutex.tryLock()) return false
            try {
                withContext(Dispatchers.IO) {
                    enqueue(context, ExistingWorkPolicy.REPLACE).result.get()
                }
                return true
            } finally {
                syncMutex.unlock()
            }
        }

        private fun enqueue(context: Context, policy: ExistingWorkPolicy): androidx.work.Operation {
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

            return WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                policy,
                workRequest
            )
        }
    }
}

internal suspend fun restoreInterruptedSync(
    task: TaskEntity,
    markPending: suspend (String, Long) -> Int
) {
    withContext(NonCancellable) {
        markPending(task.clientId, task.revision)
    }
}
