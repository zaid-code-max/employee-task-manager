package com.example.employeetaskmanager

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class TaskSyncWorkerTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var taskDao: TaskDao

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        taskDao = database.taskDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun createWorker(apiClient: TaskSyncApiClient = TaskSyncApiClient()): TaskSyncWorker {
        return TestListenableWorkerBuilder<TaskSyncWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters
                ): ListenableWorker {
                    return TaskSyncWorker(
                        appContext = appContext,
                        workerParams = workerParameters,
                        databaseProvider = { database },
                        apiClientProvider = { apiClient }
                    )
                }
            })
            .build()
    }

    @Test
    fun doWork_emptyQueue_returnsSuccess() = runBlocking {
        val worker = createWorker()

        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)
    }

    @Test
    fun doWork_successfulSync_marksTaskSynced() = runBlocking {
        val task = TaskEntity(
            id = 1L,
            title = "Task To Sync",
            clientId = "test-uuid-1234",
            revision = 1L,
            syncState = "PENDING"
        )
        taskDao.insertTask(task)

        val fakeApiClient = TaskSyncApiClient(
            baseUrl = "http://127.0.0.1:8080",
            connectionFactory = { url ->
                FakeWorkerHttpURLConnection(
                    url = url,
                    statusCode = HttpURLConnection.HTTP_OK,
                    responseBody = """{"clientId":"test-uuid-1234","revision":1,"status":"SYNCED"}"""
                )
            }
        )

        val worker = createWorker(fakeApiClient)

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        val updatedTask = taskDao.getTaskByClientId("test-uuid-1234")
        assertNotNull(updatedTask)
        assertEquals("SYNCED", updatedTask?.syncState)
    }

    @Test
    fun doWork_temporaryNetworkFailure_restoresPendingAndReturnsRetry() = runBlocking {
        val task = TaskEntity(
            id = 1L,
            title = "Retry Task",
            clientId = "retry-uuid-1234",
            revision = 1L,
            syncState = "PENDING"
        )
        taskDao.insertTask(task)

        val fakeApiClient = TaskSyncApiClient(
            baseUrl = "http://127.0.0.1:8080",
            connectionFactory = { url ->
                FakeWorkerHttpURLConnection(
                    url = url,
                    statusCode = 503,
                    errorBody = "Service Unavailable"
                )
            }
        )

        val worker = createWorker(fakeApiClient)

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.retry(), result)
        val updatedTask = taskDao.getTaskByClientId("retry-uuid-1234")
        assertNotNull(updatedTask)
        assertEquals("PENDING", updatedTask?.syncState)
    }

    @Test
    fun doWork_permanentApiFailure_marksTaskFailedWithoutRetryingThatTask() = runBlocking {
        val task = TaskEntity(
            id = 1L,
            title = "Permanent Fail Task",
            clientId = "perm-uuid-1234",
            revision = 1L,
            syncState = "PENDING"
        )
        taskDao.insertTask(task)

        val fakeApiClient = TaskSyncApiClient(
            baseUrl = "http://127.0.0.1:8080",
            connectionFactory = { url ->
                FakeWorkerHttpURLConnection(
                    url = url,
                    statusCode = 400,
                    errorBody = "Bad Request"
                )
            }
        )

        val worker = createWorker(fakeApiClient)

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        val updatedTask = taskDao.getTaskByClientId("perm-uuid-1234")
        assertNotNull(updatedTask)
        assertEquals("FAILED", updatedTask?.syncState)
    }

    @Test
    fun doWork_interruptedSyncingTask_recoversSuccessfully() = runBlocking {
        val task = TaskEntity(
            id = 1L,
            title = "Interrupted Task",
            clientId = "interrupted-uuid-1234",
            revision = 1L,
            syncState = "SYNCING"
        )
        taskDao.insertTask(task)

        val fakeApiClient = TaskSyncApiClient(
            baseUrl = "http://127.0.0.1:8080",
            connectionFactory = { url ->
                FakeWorkerHttpURLConnection(
                    url = url,
                    statusCode = HttpURLConnection.HTTP_OK,
                    responseBody = """{"clientId":"interrupted-uuid-1234","revision":1,"status":"SYNCED"}"""
                )
            }
        )

        val worker = createWorker(fakeApiClient)

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        val updatedTask = taskDao.getTaskByClientId("interrupted-uuid-1234")
        assertNotNull(updatedTask)
        assertEquals("SYNCED", updatedTask?.syncState)
    }

    @Test
    fun doWork_cancelledDuringActiveSync_restoresPending() = runBlocking {
        val task = TaskEntity(
            id = 1L,
            title = "Cancel Test Task",
            clientId = "cancel-uuid-1234",
            revision = 1L,
            syncState = "PENDING"
        )
        taskDao.insertTask(task)

        val syncStartedLatch = CountDownLatch(1)
        val syncBlockLatch = CountDownLatch(1)

        val blockingApiClient = TaskSyncApiClient(
            baseUrl = "http://127.0.0.1:8080",
            connectionFactory = { url ->
                syncStartedLatch.countDown()
                syncBlockLatch.await(5, TimeUnit.SECONDS)
                FakeWorkerHttpURLConnection(
                    url = url,
                    statusCode = HttpURLConnection.HTTP_OK,
                    responseBody = """{"clientId":"cancel-uuid-1234","revision":1,"status":"SYNCED"}"""
                )
            }
        )

        val worker = createWorker(blockingApiClient)

        val scope = CoroutineScope(Dispatchers.IO)
        val job = scope.launch {
            try {
                worker.doWork()
            } catch (_: Exception) {
            }
        }

        assertTrue(syncStartedLatch.await(5, TimeUnit.SECONDS))

        val syncingTask = taskDao.getTaskByClientId("cancel-uuid-1234")
        assertNotNull(syncingTask)
        assertEquals("SYNCING", syncingTask?.syncState)

        worker.stop(0)
        job.cancel()
        syncBlockLatch.countDown()
        job.join()

        val restoredTask = taskDao.getTaskByClientId("cancel-uuid-1234")
        assertNotNull(restoredTask)
        assertEquals("PENDING", restoredTask?.syncState)
        assertEquals("cancel-uuid-1234", restoredTask?.clientId)
        assertEquals(1L, restoredTask?.revision)
    }
}

private class FakeWorkerHttpURLConnection(
    url: URL,
    private val statusCode: Int,
    private val responseBody: String = "",
    private val errorBody: String = ""
) : HttpURLConnection(url) {

    var wasDisconnected = false
        private set

    private val requestOutputStream = ByteArrayOutputStream()

    override fun connect() {
        connected = true
    }

    override fun disconnect() {
        wasDisconnected = true
        connected = false
    }

    override fun usingProxy(): Boolean = false

    override fun getOutputStream(): OutputStream = requestOutputStream

    override fun getResponseCode(): Int = statusCode

    override fun getInputStream(): InputStream {
        return ByteArrayInputStream(responseBody.toByteArray(Charsets.UTF_8))
    }

    override fun getErrorStream(): InputStream? {
        return if (errorBody.isEmpty()) {
            null
        } else {
            ByteArrayInputStream(errorBody.toByteArray(Charsets.UTF_8))
        }
    }
}
