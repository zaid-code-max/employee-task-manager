package com.example.employeetaskmanager

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {

    private val TEST_DB = "migration-test"

    @get:Rule
    val helper: MigrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java
    )

    @Test
    @Throws(IOException::class)
    fun migrate4To5_multipleTasks_allRowsSurviveWithDefaults() {
        helper.createDatabase(TEST_DB, 4).apply {
            execSQL("INSERT INTO tasks (id, title, isCompleted, priority) VALUES (1, 'Pending V4 Task', 0, 'High')")
            execSQL("INSERT INTO tasks (id, title, isCompleted, priority) VALUES (2, 'Completed V4 Task', 1, 'Low')")
            execSQL("INSERT INTO tasks (id, title, isCompleted, priority) VALUES (3, 'Medium V4 Task', 0, 'Medium')")
            close()
        }

        val db = helper.runMigrationsAndValidate(TEST_DB, 5, true, AppDatabase.MIGRATION_4_5)

        val cursor = db.query("SELECT * FROM tasks ORDER BY id ASC")
        assertEquals(3, cursor.count)

        // Row 1
        assertTrue(cursor.moveToNext())
        assertEquals(1L, cursor.getLong(cursor.getColumnIndexOrThrow("id")))
        assertEquals("Pending V4 Task", cursor.getString(cursor.getColumnIndexOrThrow("title")))
        assertEquals(0, cursor.getInt(cursor.getColumnIndexOrThrow("isCompleted")))
        assertEquals("High", cursor.getString(cursor.getColumnIndexOrThrow("priority")))
        assertEquals(0L, cursor.getLong(cursor.getColumnIndexOrThrow("updatedAt")))
        assertEquals("PENDING", cursor.getString(cursor.getColumnIndexOrThrow("syncState")))

        // Row 2
        assertTrue(cursor.moveToNext())
        assertEquals(2L, cursor.getLong(cursor.getColumnIndexOrThrow("id")))
        assertEquals("Completed V4 Task", cursor.getString(cursor.getColumnIndexOrThrow("title")))
        assertEquals(1, cursor.getInt(cursor.getColumnIndexOrThrow("isCompleted")))
        assertEquals("Low", cursor.getString(cursor.getColumnIndexOrThrow("priority")))
        assertEquals(0L, cursor.getLong(cursor.getColumnIndexOrThrow("updatedAt")))
        assertEquals("PENDING", cursor.getString(cursor.getColumnIndexOrThrow("syncState")))

        // Row 3
        assertTrue(cursor.moveToNext())
        assertEquals(3L, cursor.getLong(cursor.getColumnIndexOrThrow("id")))
        assertEquals("Medium V4 Task", cursor.getString(cursor.getColumnIndexOrThrow("title")))
        assertEquals(0, cursor.getInt(cursor.getColumnIndexOrThrow("isCompleted")))
        assertEquals("Medium", cursor.getString(cursor.getColumnIndexOrThrow("priority")))
        assertEquals(0L, cursor.getLong(cursor.getColumnIndexOrThrow("updatedAt")))
        assertEquals("PENDING", cursor.getString(cursor.getColumnIndexOrThrow("syncState")))

        cursor.close()
    }

    @Test
    @Throws(IOException::class)
    fun migrate5To6_createsApiTasksAndMetadataTablesWithoutDataLoss() {
        helper.createDatabase(TEST_DB, 5).apply {
            execSQL("INSERT INTO tasks (id, title, isCompleted, priority, updatedAt, syncState) VALUES (1, 'V5 Task', 0, 'High', 1000, 'PENDING')")
            close()
        }

        val db = helper.runMigrationsAndValidate(TEST_DB, 6, true, AppDatabase.MIGRATION_5_6)

        val cursor = db.query("SELECT * FROM tasks WHERE id = 1")
        assertTrue(cursor.moveToFirst())
        assertEquals("V5 Task", cursor.getString(cursor.getColumnIndexOrThrow("title")))
        cursor.close()

        val apiCursor = db.query("SELECT * FROM api_tasks")
        assertNotNull(apiCursor)
        apiCursor.close()

        val metaCursor = db.query("SELECT * FROM api_cache_metadata")
        assertNotNull(metaCursor)
        metaCursor.close()
    }

    @Test
    @Throws(IOException::class)
    fun migrate6To7_addsClientIdAndRevision_assignsUniqueUUIDs() {
        helper.createDatabase(TEST_DB, 6).apply {
            execSQL("INSERT INTO tasks (id, title, isCompleted, priority, updatedAt, syncState) VALUES (1, 'V6 Task 1', 0, 'High', 1000, 'PENDING')")
            execSQL("INSERT INTO tasks (id, title, isCompleted, priority, updatedAt, syncState) VALUES (2, 'V6 Task 2', 1, 'Low', 2000, 'PENDING')")
            close()
        }

        val db = helper.runMigrationsAndValidate(TEST_DB, 7, true, AppDatabase.MIGRATION_6_7)

        val cursor = db.query("SELECT * FROM tasks ORDER BY id ASC")
        assertEquals(2, cursor.count)

        assertTrue(cursor.moveToNext())
        val clientId1 = cursor.getString(cursor.getColumnIndexOrThrow("clientId"))
        assertEquals(1L, cursor.getLong(cursor.getColumnIndexOrThrow("revision")))
        assertNotNull(UUID.fromString(clientId1)) // Validates standard UUID format

        assertTrue(cursor.moveToNext())
        val clientId2 = cursor.getString(cursor.getColumnIndexOrThrow("clientId"))
        assertEquals(1L, cursor.getLong(cursor.getColumnIndexOrThrow("revision")))
        assertNotNull(UUID.fromString(clientId2)) // Validates standard UUID format

        assertTrue(clientId1 != clientId2) // Validates uniqueness
        cursor.close()
    }

    @Test
    @Throws(IOException::class)
    fun migrate4To6_sequentialMigration_succeedsWithoutDataLoss() {
        helper.createDatabase(TEST_DB, 4).apply {
            execSQL("INSERT INTO tasks (id, title, isCompleted, priority) VALUES (1, 'V4 Task', 0, 'High')")
            close()
        }

        val db = helper.runMigrationsAndValidate(TEST_DB, 6, true, AppDatabase.MIGRATION_4_5, AppDatabase.MIGRATION_5_6)

        val cursor = db.query("SELECT * FROM tasks WHERE id = 1")
        assertTrue(cursor.moveToFirst())
        assertEquals("V4 Task", cursor.getString(cursor.getColumnIndexOrThrow("title")))
        assertEquals(0L, cursor.getLong(cursor.getColumnIndexOrThrow("updatedAt")))
        assertEquals("PENDING", cursor.getString(cursor.getColumnIndexOrThrow("syncState")))
        cursor.close()
    }

    @Test
    fun testFreshVersion7Database() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val dao = db.taskDao()
        val apiDao = db.apiTaskDao()
        assertNotNull(dao)
        assertNotNull(apiDao)
        db.close()
    }
}
