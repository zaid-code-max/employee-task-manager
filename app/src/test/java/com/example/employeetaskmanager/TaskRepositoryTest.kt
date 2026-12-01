package com.example.employeetaskmanager

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskRepositoryTest {

    @Test
    fun allTasks_returnsDaoTasks() = runTest {
        val initialTasks = listOf(TaskEntity(id = 1L, title = "Task 1"))
        val fakeDao = TestFakeTaskDao(initialTasks)
        val fakeApi = TestFakeApiDataSource(Result.success(emptyList()))
        val repository = TaskRepository(fakeDao, fakeApi)

        val tasks = repository.allTasks.first()
        assertEquals(initialTasks, tasks)
    }

    @Test
    fun insertTask_delegatesToDao() = runTest {
        val fakeDao = TestFakeTaskDao()
        val fakeApi = TestFakeApiDataSource(Result.success(emptyList()))
        val repository = TaskRepository(fakeDao, fakeApi)

        val newTask = TaskEntity(title = "New Task")
        repository.insertTask(newTask)

        val tasks = repository.allTasks.first()
        assertEquals(1, tasks.size)
        assertEquals("New Task", tasks[0].title)
    }

    @Test
    fun updateTaskCompletion_delegatesToDao() = runTest {
        val initialTasks = listOf(TaskEntity(id = 1L, title = "Task 1", isCompleted = false))
        val fakeDao = TestFakeTaskDao(initialTasks)
        val fakeApi = TestFakeApiDataSource(Result.success(emptyList()))
        val repository = TaskRepository(fakeDao, fakeApi)

        repository.updateTaskCompletion(1L, true)

        val tasks = repository.allTasks.first()
        assertTrue(tasks[0].isCompleted)
    }

    @Test
    fun deleteTask_delegatesToDao() = runTest {
        val initialTasks = listOf(TaskEntity(id = 1L, title = "Task 1"))
        val fakeDao = TestFakeTaskDao(initialTasks)
        val fakeApi = TestFakeApiDataSource(Result.success(emptyList()))
        val repository = TaskRepository(fakeDao, fakeApi)

        repository.deleteTask(1L)

        val tasks = repository.allTasks.first()
        assertTrue(tasks.isEmpty())
    }

    @Test
    fun fetchApiTasks_success_returnsTasks() = runTest {
        val apiTasks = listOf(ApiTaskDto(userId = 1, id = 10L, title = "API Task", completed = false))
        val fakeDao = TestFakeTaskDao()
        val fakeApiDao = TestFakeApiTaskDao()
        val fakeApi = TestFakeApiDataSource(Result.success(apiTasks))
        val repository = TaskRepository(fakeDao, fakeApi, fakeApiDao)

        val result = repository.fetchApiTasks()
        assertTrue(result.isSuccess)
        assertEquals(apiTasks, result.getOrThrow())

        val snapshot = repository.apiCacheSnapshot.first()
        assertEquals(apiTasks, snapshot.tasks)
        assertTrue(snapshot.isInitialized)
    }

    @Test
    fun fetchApiTasks_failure_preservesExceptionAndRetainsCache() = runTest {
        val existingCachedTasks = listOf(ApiTaskEntity(remoteId = 5L, userId = 1, title = "Cached API Task", completed = false))
        val fakeDao = TestFakeTaskDao()
        val fakeApiDao = TestFakeApiTaskDao(initialTasks = existingCachedTasks, initialMetadata = ApiCacheMetadataEntity(isInitialized = true))
        val exception = RuntimeException("API Error")
        val fakeApi = TestFakeApiDataSource(Result.failure(exception))
        val repository = TaskRepository(fakeDao, fakeApi, fakeApiDao)

        val result = repository.fetchApiTasks()
        assertTrue(result.isFailure)
        assertEquals("API Error", result.exceptionOrNull()?.message)

        val snapshot = repository.apiCacheSnapshot.first()
        assertEquals(1, snapshot.tasks.size)
        assertEquals("Cached API Task", snapshot.tasks[0].title)
    }
}

private class TestFakeTaskDao(
    initialTasks: List<TaskEntity> = emptyList()
) : TaskDao {
    private val tasks = MutableStateFlow(initialTasks)
    private var nextId = (initialTasks.maxOfOrNull { it.id } ?: 0L) + 1L

    override fun getAllTasks(): Flow<List<TaskEntity>> = tasks

    override suspend fun insertTask(task: TaskEntity) {
        val savedTask = if (task.id == 0L) task.copy(id = nextId++) else task
        tasks.value = tasks.value.filterNot { it.id == savedTask.id } + savedTask
    }

    override suspend fun updateTaskCompletion(taskId: Long, isCompleted: Boolean, updatedAt: Long, syncState: String) {
        tasks.value = tasks.value.map {
            if (it.id == taskId) it.copy(isCompleted = isCompleted, updatedAt = updatedAt, syncState = syncState, revision = it.revision + 1) else it
        }
    }


    override fun getTaskById(taskId: Long): Flow<TaskEntity?> =
        tasks.map { list -> list.find { it.id == taskId } }

    override suspend fun getTaskByClientId(clientId: String): TaskEntity? =
        tasks.value.find { it.clientId == clientId }

    override suspend fun updateTaskLocally(
        taskId: Long, title: String, priority: String,
        isCompleted: Boolean, updatedAt: Long
    ) {
        tasks.value = tasks.value.map {
            if (it.id == taskId) it.copy(
                title = title, priority = priority,
                isCompleted = isCompleted, updatedAt = updatedAt,
                syncState = "PENDING", revision = it.revision + 1
            ) else it
        }
    }

    override suspend fun getPendingSyncTasks() =
        tasks.value.filter { it.syncState == "PENDING" }.sortedBy { it.updatedAt }

    private fun transition(id: String, rev: Long, from: String, to: String): Int {
        var count = 0
        tasks.value = tasks.value.map {
            if (it.clientId == id && it.revision == rev && it.syncState == from) {
                count++
                it.copy(syncState = to)
            } else it
        }
        return count
    }

    override suspend fun markTaskSyncing(clientId: String, expectedRevision: Long) =
        transition(clientId, expectedRevision, "PENDING", "SYNCING")

    override suspend fun markTaskSynced(clientId: String, expectedRevision: Long) =
        transition(clientId, expectedRevision, "SYNCING", "SYNCED")

    override suspend fun markTaskSyncFailed(clientId: String, expectedRevision: Long) =
        transition(clientId, expectedRevision, "SYNCING", "FAILED")

    override suspend fun markTaskPending(clientId: String, expectedRevision: Long) =
        transition(clientId, expectedRevision, "SYNCING", "PENDING")

    override suspend fun recoverInterruptedSyncs(): Int {
        val count = tasks.value.count { it.syncState == "SYNCING" }
        tasks.value = tasks.value.map {
            if (it.syncState == "SYNCING") it.copy(syncState = "PENDING") else it
        }
        return count
    }

    override suspend fun deleteTask(taskId: Long) {
        tasks.value = tasks.value.filterNot { it.id == taskId }
    }
}

private class TestFakeApiTaskDao(
    initialTasks: List<ApiTaskEntity> = emptyList(),
    initialMetadata: ApiCacheMetadataEntity? = null
) : ApiTaskDao {
    private val tasks = MutableStateFlow(initialTasks)
    private val metadata = MutableStateFlow(initialMetadata)

    override fun getAllApiTasks(): Flow<List<ApiTaskEntity>> = tasks

    override fun getCacheMetadata(key: String): Flow<ApiCacheMetadataEntity?> = metadata

    override fun getRawCacheRows(key: String): Flow<List<ApiTaskCacheRow>> {
        return combine(tasks, metadata) { taskList, meta ->
            if (taskList.isEmpty()) {
                if (meta == null) emptyList()
                else listOf(ApiTaskCacheRow(null, null, null, null, meta.key, meta.lastFetchedAt, meta.isInitialized))
            } else {
                taskList.map {
                    ApiTaskCacheRow(it.remoteId, it.userId, it.title, it.completed, meta?.key, meta?.lastFetchedAt, meta?.isInitialized)
                }
            }
        }
    }

    override suspend fun insertApiTasks(tasks: List<ApiTaskEntity>) {
        this.tasks.value = this.tasks.value + tasks
    }

    override suspend fun clearApiTasks() {
        this.tasks.value = emptyList()
    }

    override suspend fun setCacheMetadata(metadata: ApiCacheMetadataEntity) {
        this.metadata.value = metadata
    }
}

private class TestFakeApiDataSource(
    private val response: Result<List<ApiTaskDto>>
) : TaskApiDataSource {
    override suspend fun fetchTasks(): Result<List<ApiTaskDto>> = response
}
