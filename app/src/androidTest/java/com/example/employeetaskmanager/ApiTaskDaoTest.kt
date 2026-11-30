package com.example.employeetaskmanager

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ApiTaskDaoTest {

    private lateinit var database: AppDatabase
    private lateinit var apiTaskDao: ApiTaskDao
    private lateinit var taskDao: TaskDao

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        apiTaskDao = database.apiTaskDao()
        taskDao = database.taskDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun apiCachePersistence_replacesAndRetrievesTasksAndMetadata() = runBlocking {
        val apiTasks = listOf(
            ApiTaskEntity(remoteId = 101L, userId = 1, title = "API Task 1", completed = false),
            ApiTaskEntity(remoteId = 102L, userId = 1, title = "API Task 2", completed = true)
        )
        val metadata = ApiCacheMetadataEntity(lastFetchedAt = 5000L, isInitialized = true)

        apiTaskDao.replaceApiTasksWithMetadata(apiTasks, metadata)

        val snapshot = apiTaskDao.getApiCacheSnapshot().first()
        assertEquals(2, snapshot.tasks.size)
        assertEquals(101L, snapshot.tasks[0].remoteId)
        assertEquals(102L, snapshot.tasks[1].remoteId)
        assertNotNull(snapshot.metadata)
        assertTrue(snapshot.metadata?.isInitialized == true)
        assertEquals(5000L, snapshot.metadata?.lastFetchedAt)
    }

    @Test
    fun duplicateRemoteIds_replacesExistingRowWithoutDuplication() = runBlocking {
        val task1 = ApiTaskEntity(remoteId = 50L, userId = 1, title = "Original Title", completed = false)
        val task2 = ApiTaskEntity(remoteId = 50L, userId = 1, title = "Updated Title", completed = true)

        apiTaskDao.insertApiTasks(listOf(task1))
        apiTaskDao.insertApiTasks(listOf(task2))

        val tasks = apiTaskDao.getAllApiTasks().first()
        assertEquals(1, tasks.size)
        assertEquals("Updated Title", tasks[0].title)
        assertTrue(tasks[0].completed)
    }

    @Test
    fun emptyApiResponse_clearsApiTasksAndPreservesLocalTasks() = runBlocking {
        val localTask = TaskEntity(id = 101L, title = "Local Task 101")
        taskDao.insertTask(localTask)

        val apiTask = ApiTaskEntity(remoteId = 101L, userId = 1, title = "API Task 101", completed = false)
        apiTaskDao.replaceApiTasksWithMetadata(listOf(apiTask))

        // Perform empty replacement
        apiTaskDao.replaceApiTasksWithMetadata(emptyList(), ApiCacheMetadataEntity(isInitialized = true))

        val apiTasks = apiTaskDao.getAllApiTasks().first()
        assertTrue(apiTasks.isEmpty())

        val localTasks = taskDao.getAllTasks().first()
        assertEquals(1, localTasks.size)
        assertEquals("Local Task 101", localTasks[0].title)
    }

    @Test
    fun localAndRemoteIdsDoNotInterfere() = runBlocking {
        // Same ID 999L in both local tasks and remote api_tasks
        val localTask = TaskEntity(id = 999L, title = "Local Task 999")
        val remoteTask = ApiTaskEntity(remoteId = 999L, userId = 2, title = "Remote Task 999", completed = true)

        taskDao.insertTask(localTask)
        apiTaskDao.insertApiTasks(listOf(remoteTask))

        val localList = taskDao.getAllTasks().first()
        val remoteList = apiTaskDao.getAllApiTasks().first()

        assertEquals(1, localList.size)
        assertEquals(1, remoteList.size)
        assertEquals("Local Task 999", localList[0].title)
        assertEquals("Remote Task 999", remoteList[0].title)
        assertFalse(localList[0].isCompleted)
        assertTrue(remoteList[0].completed)
    }
}
