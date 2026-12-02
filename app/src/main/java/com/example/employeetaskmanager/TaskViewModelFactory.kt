package com.example.employeetaskmanager

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider

class TaskViewModelFactory(private val context: Context) : ViewModelProvider.Factory {

    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(TaskViewModel::class.java)) {
            val database = AppDatabase.getDatabase(context)
            val repository = TaskRepository(
                taskDao = database.taskDao(),
                taskApiClient = TaskApiClient(simulatedDelayMs = if ((context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) 7000L else 0L),
                apiTaskDao = database.apiTaskDao(),
                scheduleSync = { TaskSyncWorker.schedule(context.applicationContext) }
            )
            @Suppress("UNCHECKED_CAST")
            return TaskViewModel(repository) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
