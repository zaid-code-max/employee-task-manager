package com.example.employeetaskmanager

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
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

class TaskViewModel(private val repository: TaskRepository) : ViewModel() {

    private val _currentFilter = MutableStateFlow(TaskFilter.ALL)
    val currentFilter: StateFlow<TaskFilter> = _currentFilter

    private val _isNetworkLoading = MutableStateFlow(false)
    private val _networkErrorMessage = MutableStateFlow<String?>(null)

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

    fun loadApiTasks(forceRefresh: Boolean = false) {
        val currentState = apiTaskState.value

        if (_isNetworkLoading.value) return
        if (!forceRefresh && currentState !is ApiTaskUiState.Idle) return

        viewModelScope.launch {
            _isNetworkLoading.value = true
            _networkErrorMessage.value = null

            val result = repository.fetchApiTasks()

            _isNetworkLoading.value = false

            if (result.isFailure) {
                val exception = result.exceptionOrNull()
                if (exception is CancellationException) {
                    throw exception
                }
                _networkErrorMessage.value = exception?.message ?: "Unable to load API tasks. Please try again."
            }
        }
    }

    fun setFilter(filter: TaskFilter) {
        _currentFilter.value = filter
    }

    fun insertTask(title: String, priority: String = "Medium") {
        if (title.isBlank()) return
        viewModelScope.launch {
            repository.insertTask(TaskEntity(title = title.trim(), priority = priority))
        }
    }

    fun updateTaskCompletion(taskId: Long, isCompleted: Boolean) {
        viewModelScope.launch {
            repository.updateTaskCompletion(taskId, isCompleted)
        }
    }

    fun deleteTask(taskId: Long) {
        viewModelScope.launch {
            repository.deleteTask(taskId)
        }
    }
}
