package com.example.employeetaskmanager

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class TaskFilter {
    ALL, PENDING, COMPLETED
}

sealed class ApiTaskUiState {
    object Idle : ApiTaskUiState()
    object Loading : ApiTaskUiState()
    data class Success(
        val tasks: List<ApiTaskDto>,
        val isRefreshing: Boolean = false,
        val errorMessage: String? = null
    ) : ApiTaskUiState()
    object Empty : ApiTaskUiState()
    data class Error(val message: String) : ApiTaskUiState()
}

data class LocalTaskListState(
    val tasks: List<TaskEntity>,
    val refreshGeneration: Long = 0L,
    val isManualRefresh: Boolean = false
)

class TaskViewModel(private val repository: TaskRepository) : ViewModel() {

    private val _currentFilter = MutableStateFlow(TaskFilter.ALL)
    val currentFilter: StateFlow<TaskFilter> = _currentFilter

    private val _isNetworkLoading = MutableStateFlow(false)
    private val _networkErrorMessage = MutableStateFlow<String?>(null)

    private val _manualRefreshGeneration = MutableStateFlow(0L)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val reloadedRoomTasks: Flow<Pair<List<TaskEntity>, Long>> = _manualRefreshGeneration.flatMapLatest { gen ->
        repository.allTasks.map { tasks -> Pair(tasks, gen) }
    }

    val allTasks: StateFlow<List<TaskEntity>> = repository.allTasks.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    val filteredTasks: StateFlow<List<TaskEntity>> = combine(repository.allTasks, _currentFilter) { tasks, filter ->
        when (filter) {
            TaskFilter.ALL -> tasks
            TaskFilter.PENDING -> tasks.filter { !it.isCompleted }
            TaskFilter.COMPLETED -> tasks.filter { it.isCompleted }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    val localTaskListState: StateFlow<LocalTaskListState> = combine(
        reloadedRoomTasks,
        _currentFilter
    ) { (tasks, gen), filter ->
        val filtered = when (filter) {
            TaskFilter.ALL -> tasks
            TaskFilter.PENDING -> tasks.filter { !it.isCompleted }
            TaskFilter.COMPLETED -> tasks.filter { it.isCompleted }
        }
        LocalTaskListState(
            tasks = ArrayList(filtered),
            refreshGeneration = gen,
            isManualRefresh = gen > 0L
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = LocalTaskListState(emptyList())
    )

    val apiTaskState: StateFlow<ApiTaskUiState> = combine(
        repository.apiCacheSnapshot,
        _isNetworkLoading,
        _networkErrorMessage
    ) { snapshot, isLoading, errorMessage ->
        val tasks = snapshot.tasks
        val isInitialized = snapshot.isInitialized

        when {
            isLoading -> {
                if (tasks.isNotEmpty()) {
                    ApiTaskUiState.Success(tasks, isRefreshing = true)
                } else {
                    ApiTaskUiState.Loading
                }
            }
            errorMessage != null -> {
                if (tasks.isNotEmpty()) {
                    ApiTaskUiState.Success(tasks, errorMessage = errorMessage)
                } else {
                    ApiTaskUiState.Error(errorMessage)
                }
            }
            isInitialized && tasks.isEmpty() -> ApiTaskUiState.Empty
            tasks.isNotEmpty() -> ApiTaskUiState.Success(tasks)
            else -> ApiTaskUiState.Idle
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = ApiTaskUiState.Idle
    )

    private var apiLoadJob: Job? = null
    private var requestGeneration = 0L
    private var hasRequestedApiTasks = false

    fun loadApiTasks(forceRefresh: Boolean = false) {
        if (_isNetworkLoading.value) return
        if (!forceRefresh && hasRequestedApiTasks) return

        hasRequestedApiTasks = true
        _isNetworkLoading.value = true
        _networkErrorMessage.value = null

        val generation = ++requestGeneration
        val previousJob = apiLoadJob

        apiLoadJob = viewModelScope.launch {
            try {
                previousJob?.join()
                val result = repository.fetchApiTasks()

                if (generation != requestGeneration) return@launch

                val error = result.exceptionOrNull()
                if (error is CancellationException) throw error
                _networkErrorMessage.value = error?.message
                    ?: if (result.isFailure) "Unable to load API tasks." else null
            } finally {
                if (generation == requestGeneration) {
                    _isNetworkLoading.value = false
                }
            }
        }
    }

    fun cancelApiLoad() {
        if (!_isNetworkLoading.value) return
        requestGeneration++
        apiLoadJob?.cancel()
        hasRequestedApiTasks = false
        _isNetworkLoading.value = false
    }

    fun setFilter(filter: TaskFilter) {
        _currentFilter.value = filter
    }

    private val _isAddingTask = MutableStateFlow(false)
    val isAddingTask: StateFlow<Boolean> = _isAddingTask

    private val _completingTaskIds = MutableStateFlow<Set<Long>>(emptySet())
    val completingTaskIds: StateFlow<Set<Long>> = _completingTaskIds

    private val _localActionError = MutableStateFlow<String?>(null)
    val localActionError: StateFlow<String?> = _localActionError

    fun clearLocalActionError() {
        _localActionError.value = null
    }

    fun requestLocalTaskRefresh() {
        _manualRefreshGeneration.value += 1L
    }

    fun insertTask(title: String, priority: String = "Medium"): Boolean {
        if (title.isBlank() || _isAddingTask.value) return false
        _isAddingTask.value = true

        viewModelScope.launch {
            try {
                repository.insertTask(TaskEntity(title = title.trim(), priority = priority))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _localActionError.value = "Unable to add task."
            } finally {
                _isAddingTask.value = false
            }
        }
        return true
    }

    fun updateTaskCompletion(taskId: Long, isCompleted: Boolean) {
        if (!isCompleted || taskId in _completingTaskIds.value) return

        _completingTaskIds.value = _completingTaskIds.value + taskId

        viewModelScope.launch {
            try {
                val task = repository.allTasks.first().find { it.id == taskId }
                if (task != null && !task.isCompleted) {
                    repository.updateTaskCompletion(taskId, true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _localActionError.value = "Unable to complete task."
            } finally {
                _completingTaskIds.value = _completingTaskIds.value - taskId
            }
        }
    }

    fun deleteTask(taskId: Long) {
        viewModelScope.launch {
            repository.deleteTask(taskId)
        }
    }
}
