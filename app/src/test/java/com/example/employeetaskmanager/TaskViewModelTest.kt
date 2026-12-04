package com.example.employeetaskmanager

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TaskViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        api: TaskApiDataSource = FakeApiDataSource(Result.success(emptyList())),
        dao: TaskDao = FakeTaskDao(),
        apiDao: ApiTaskDao = FakeApiTaskDao()
    ): TaskViewModel {
        return TaskViewModel(TaskRepository(dao, api, apiDao))
    }

    @Test
    fun repeatedCompleteTaps_onlyOneUpdate() = runTest(testDispatcher) {
        val task = TaskEntity(id = 1L, title = "Concurrency Test")
        val dao = FakeTaskDao(listOf(task))
        val release = CompletableDeferred<Unit>()
        var calls = 0

        val slowDao = object : TaskDao by dao {
            override suspend fun updateTaskCompletion(
                taskId: Long, isCompleted: Boolean,
                updatedAt: Long, syncState: String
            ) {
                calls++
                release.await()
                dao.updateTaskCompletion(taskId, isCompleted, updatedAt, syncState)
            }
        }

        val vm = createViewModel(dao = slowDao)

        repeat(10) { vm.updateTaskCompletion(1L, true) }
        runCurrent()
        repeat(10) { vm.updateTaskCompletion(1L, true) }
        runCurrent()

        assertEquals(1, calls)

        release.complete(Unit)
        advanceUntilIdle()

        vm.updateTaskCompletion(1L, true)
        advanceUntilIdle()

        val saved = dao.getTaskByClientId(task.clientId)!!
        assertTrue(saved.isCompleted)
        assertEquals(2L, saved.revision)
        assertEquals(1, calls)
        assertTrue(vm.completingTaskIds.value.isEmpty())
    }

    @Test
    fun cancelledApiRequest_doesNotOverwriteNewState() = runTest(testDispatcher) {
        val first = CompletableDeferred<Result<List<ApiTaskDto>>>()
        val second = CompletableDeferred<Result<List<ApiTaskDto>>>()
        var calls = 0
        var cancelled = false

        val api = object : TaskApiDataSource {
            override suspend fun fetchTasks(): Result<List<ApiTaskDto>> {
                calls++
                if (calls == 1) {
                    try {
                        return first.await()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        cancelled = true
                        throw e
                    }
                }
                return second.await()
            }
        }

        val vm = createViewModel(api = api)
        vm.loadApiTasks()
        runCurrent()

        assertEquals(ApiTaskUiState.Loading, vm.apiTaskState.value)

        vm.cancelApiLoad()
        vm.loadApiTasks()
        runCurrent()

        assertTrue(cancelled)
        assertEquals(2, calls)

        first.complete(Result.success(listOf(
            ApiTaskDto(1, 1L, "Obsolete task", false)
        )))
        runCurrent()

        assertEquals(ApiTaskUiState.Loading, vm.apiTaskState.value)

        val latest = listOf(ApiTaskDto(1, 2L, "Latest task", false))
        second.complete(Result.success(latest))
        advanceUntilIdle()

        assertEquals(ApiTaskUiState.Success(latest), vm.apiTaskState.value)
    }

    @Test
    fun initialApiTaskState_isIdle() = runTest(testDispatcher) {
        val viewModel = createViewModel()

        assertEquals(ApiTaskUiState.Idle, viewModel.apiTaskState.value)
    }

    @Test
    fun loadApiTasks_success_returnsSuccessState() = runTest(testDispatcher) {
        val tasks = listOf(
            ApiTaskDto(1, 10L, "Prepare report", false),
            ApiTaskDto(2, 20L, "Review project", true)
        )
        val api = FakeApiDataSource(Result.success(tasks))
        val viewModel = createViewModel(api)

        viewModel.loadApiTasks()
        advanceUntilIdle()

        assertEquals(ApiTaskUiState.Success(tasks), viewModel.apiTaskState.value)
        assertEquals(1, api.callCount)
    }

    @Test
    fun loadApiTasks_emptyResponse_returnsEmptyState() = runTest(testDispatcher) {
        val api = FakeApiDataSource(Result.success(emptyList()))
        val viewModel = createViewModel(api)

        viewModel.loadApiTasks()
        advanceUntilIdle()

        assertEquals(ApiTaskUiState.Empty, viewModel.apiTaskState.value)
    }

    @Test
    fun loadApiTasks_failure_returnsErrorState() = runTest(testDispatcher) {
        val api = FakeApiDataSource(
            Result.failure(IllegalStateException("Network unavailable"))
        )
        val viewModel = createViewModel(api)

        viewModel.loadApiTasks()
        advanceUntilIdle()

        assertEquals(
            ApiTaskUiState.Error("Network unavailable"),
            viewModel.apiTaskState.value
        )
    }

    @Test
    fun loadApiTasks_failureWithExistingCache_retainsCachedTasksInSuccessState() = runTest(testDispatcher) {
        val existingCachedTasks = listOf(ApiTaskEntity(remoteId = 1L, userId = 1, title = "Cached Task", completed = false))
        val apiDao = FakeApiTaskDao(initialTasks = existingCachedTasks, initialMetadata = ApiCacheMetadataEntity(isInitialized = true))
        val api = FakeApiDataSource(Result.failure(IllegalStateException("Network offline")))
        val viewModel = createViewModel(api = api, apiDao = apiDao)

        advanceUntilIdle()
        viewModel.loadApiTasks(forceRefresh = true)
        advanceUntilIdle()

        val state = viewModel.apiTaskState.value
        assertTrue(state is ApiTaskUiState.Success)
        assertEquals("Network offline", (state as ApiTaskUiState.Success).errorMessage)
        assertEquals(1, state.tasks.size)
        assertEquals("Cached Task", state.tasks[0].title)
    }

    @Test
    fun loadApiTasks_emitsLoadingBeforeResult() = runTest(testDispatcher) {
        val response = CompletableDeferred<Result<List<ApiTaskDto>>>()
        val api = DeferredFakeApiDataSource(response)
        val viewModel = createViewModel(api)

        viewModel.loadApiTasks()
        runCurrent()

        assertEquals(ApiTaskUiState.Loading, viewModel.apiTaskState.value)

        response.complete(Result.success(emptyList()))
        advanceUntilIdle()

        assertEquals(ApiTaskUiState.Empty, viewModel.apiTaskState.value)
    }

    @Test
    fun loadApiTasks_whileLoading_ignoresDuplicateRequest() = runTest(testDispatcher) {
        val response = CompletableDeferred<Result<List<ApiTaskDto>>>()
        val api = DeferredFakeApiDataSource(response)
        val viewModel = createViewModel(api)

        viewModel.loadApiTasks()
        runCurrent()

        viewModel.loadApiTasks()
        runCurrent()

        assertEquals(1, api.callCount)

        response.complete(Result.success(emptyList()))
        advanceUntilIdle()

        assertEquals(ApiTaskUiState.Empty, viewModel.apiTaskState.value)
    }

    @Test
    fun loadApiTasks_afterSuccessWithoutForceRefresh_doesNotFetchAgain() =
        runTest(testDispatcher) {
            val api = FakeApiDataSource(Result.success(emptyList()))
            val viewModel = createViewModel(api)

            viewModel.loadApiTasks()
            advanceUntilIdle()

            viewModel.loadApiTasks()
            advanceUntilIdle()

            assertEquals(1, api.callCount)
        }

    @Test
    fun loadApiTasks_forceRefresh_fetchesAgain() = runTest(testDispatcher) {
        val api = FakeApiDataSource(Result.success(emptyList()))
        val viewModel = createViewModel(api)

        viewModel.loadApiTasks()
        advanceUntilIdle()

        viewModel.loadApiTasks(forceRefresh = true)
        advanceUntilIdle()

        assertEquals(2, api.callCount)
    }

    @Test
    fun setFilter_pending_showsOnlyPendingTasks() = runTest(testDispatcher) {
        val pending = TaskEntity(id = 1L, title = "Pending task")
        val completed = TaskEntity(
            id = 2L,
            title = "Completed task",
            isCompleted = true
        )
        val dao = FakeTaskDao(listOf(pending, completed))
        val viewModel = createViewModel(dao = dao)

        advanceUntilIdle()
        viewModel.setFilter(TaskFilter.PENDING)
        advanceUntilIdle()

        assertEquals(listOf(pending), viewModel.filteredTasks.value)
    }
}

private class FakeApiDataSource(
    var response: Result<List<ApiTaskDto>>
) : TaskApiDataSource {

    var callCount = 0
        private set

    override suspend fun fetchTasks(): Result<List<ApiTaskDto>> {
        callCount++
        return response
    }
}

private class DeferredFakeApiDataSource(
    private val response: CompletableDeferred<Result<List<ApiTaskDto>>>
) : TaskApiDataSource {

    var callCount = 0
        private set

    override suspend fun fetchTasks(): Result<List<ApiTaskDto>> {
        callCount++
        return response.await()
    }
}

private class FakeTaskDao(
    initialTasks: List<TaskEntity> = emptyList()
) : TaskDao {

    private val tasks = MutableStateFlow(initialTasks)
    private var nextId = (initialTasks.maxOfOrNull { it.id } ?: 0L) + 1L

    override fun getAllTasks(): Flow<List<TaskEntity>> = tasks

    override suspend fun insertTask(task: TaskEntity) {
        val savedTask = if (task.id == 0L) {
            task.copy(id = nextId++)
        } else {
            task
        }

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

private class FakeApiTaskDao(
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
