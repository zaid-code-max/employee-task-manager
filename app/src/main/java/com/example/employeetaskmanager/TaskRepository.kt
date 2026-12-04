package com.example.employeetaskmanager

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

private val apiFetchMutex = Mutex()

data class ApiTaskCacheSnapshotDto(
    val tasks: List<ApiTaskDto>,
    val isInitialized: Boolean,
    val lastFetchedAt: Long?
)

class TaskRepository(
    private val taskDao: TaskDao,
    private val taskApiClient: TaskApiDataSource = TaskApiClient(),
    private val apiTaskDao: ApiTaskDao? = null,
    private val scheduleSync: () -> Unit = {}
) {

    val allTasks: Flow<List<TaskEntity>> = taskDao.getAllTasks()

    val cachedApiTasks: Flow<List<ApiTaskDto>> = apiTaskDao?.getAllApiTasks()?.map { list ->
        list.map { it.toDto() }
    } ?: flowOf(emptyList())

    val cacheMetadata: Flow<ApiCacheMetadataEntity?> = apiTaskDao?.getCacheMetadata()
        ?: flowOf(null)

    val apiCacheSnapshot: Flow<ApiTaskCacheSnapshotDto> = apiTaskDao?.getApiCacheSnapshot()?.map { snapshot ->
        ApiTaskCacheSnapshotDto(
            tasks = snapshot.tasks.map { it.toDto() },
            isInitialized = snapshot.metadata?.isInitialized ?: false,
            lastFetchedAt = snapshot.metadata?.lastFetchedAt
        )
    } ?: flowOf(ApiTaskCacheSnapshotDto(emptyList(), isInitialized = false, lastFetchedAt = null))

    suspend fun insertTask(task: TaskEntity) {
        taskDao.insertTask(task)
        scheduleSync()
    }

    suspend fun updateTaskCompletion(taskId: Long, isCompleted: Boolean) {
        taskDao.updateTaskCompletion(taskId, isCompleted)
        scheduleSync()
    }

    suspend fun deleteTask(taskId: Long) {
        taskDao.deleteTask(taskId)
    }

    suspend fun fetchApiTasks(): Result<List<ApiTaskDto>> = apiFetchMutex.withLock {
        try {
            val result = taskApiClient.fetchTasks()
            currentCoroutineContext().ensureActive()
            if (result.isSuccess) {
                val dtos = result.getOrDefault(emptyList())
                apiTaskDao?.replaceApiTasksWithMetadata(
                    dtos.map { it.toEntity() },
                    ApiCacheMetadataEntity(isInitialized = true, lastFetchedAt = System.currentTimeMillis())
                )
            }
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
