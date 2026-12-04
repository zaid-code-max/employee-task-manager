package com.example.employeetaskmanager

import android.app.Application

class TaskManagerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        TaskSyncWorker.schedule(this)
    }
}
