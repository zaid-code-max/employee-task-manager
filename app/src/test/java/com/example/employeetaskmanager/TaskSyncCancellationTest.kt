package com.example.employeetaskmanager

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class TaskSyncCancellationTest {

    @Test
    fun cancelledSync_restoresMatchingTaskToPending() = runTest {
        val task = TaskEntity(title = "Cancellation test")
        val calls = mutableListOf<Pair<String, Long>>()

        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                restoreInterruptedSync(task) { id, revision ->
                    delay(1)
                    calls.add(id to revision)
                    1
                }
            }
        }

        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertEquals(listOf(task.clientId to task.revision), calls)
    }
}
