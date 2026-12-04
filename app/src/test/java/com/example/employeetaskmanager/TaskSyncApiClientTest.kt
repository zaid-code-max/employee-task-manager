package com.example.employeetaskmanager

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

class TaskSyncApiClientTest {

    private val testTask = TaskEntity(
        id = 1L,
        title = "Sync Test Task",
        isCompleted = false,
        priority = "High",
        updatedAt = 10000L,
        syncState = "PENDING",
        clientId = "550e8400-e29b-41d4-a716-446655440000",
        revision = 1L
    )

    @Test
    fun syncTask_successful2xxResponse_returnsTaskSyncResponseDto() = runBlocking {
        var fakeConnection: FakeSyncHttpURLConnection? = null
        val responseJson = """{"clientId":"550e8400-e29b-41d4-a716-446655440000","revision":1,"status":"SYNCED"}"""

        val client = TaskSyncApiClient(
            baseUrl = "http://127.0.0.1:8080",
            connectionFactory = { url ->
                FakeSyncHttpURLConnection(
                    url = url,
                    statusCode = HttpURLConnection.HTTP_OK,
                    responseBody = responseJson
                ).also { fakeConnection = it }
            }
        )

        val result = client.syncTask(testTask)

        assertTrue(result.isSuccess)
        val dto = result.getOrThrow()
        assertEquals("550e8400-e29b-41d4-a716-446655440000", dto.clientId)
        assertEquals(1L, dto.revision)
        assertEquals("SYNCED", dto.status)

        assertNotNull(fakeConnection)
        assertEquals("PUT", fakeConnection?.requestMethod)
        assertEquals("application/json", fakeConnection?.getRequestProperty("Content-Type"))
        assertTrue(fakeConnection?.wasDisconnected == true)
    }

    @Test
    fun syncTask_retryableErrors_408_429_5xx_returnsRetryableFailure() = runBlocking {
        val retryableCodes = listOf(408, 429, 500, 503)

        for (code in retryableCodes) {
            var fakeConnection: FakeSyncHttpURLConnection? = null

            val client = TaskSyncApiClient(
                baseUrl = "http://127.0.0.1:8080",
                connectionFactory = { url ->
                    FakeSyncHttpURLConnection(
                        url = url,
                        statusCode = code,
                        errorBody = "Retryable error $code"
                    ).also { fakeConnection = it }
                }
            )

            val result = client.syncTask(testTask)

            assertTrue(result.isFailure)
            val exception = result.exceptionOrNull()
            assertTrue(exception is TaskSyncException.Retryable)
            assertEquals(code, (exception as TaskSyncException.Retryable).statusCode)
            assertTrue(fakeConnection?.wasDisconnected == true)
        }
    }

    @Test
    fun syncTask_permanentErrors_4xx_returnsPermanentFailure() = runBlocking {
        val permanentCodes = listOf(400, 401, 403, 404, 409)

        for (code in permanentCodes) {
            var fakeConnection: FakeSyncHttpURLConnection? = null

            val client = TaskSyncApiClient(
                baseUrl = "http://127.0.0.1:8080",
                connectionFactory = { url ->
                    FakeSyncHttpURLConnection(
                        url = url,
                        statusCode = code,
                        errorBody = "Permanent error $code"
                    ).also { fakeConnection = it }
                }
            )

            val result = client.syncTask(testTask)

            assertTrue(result.isFailure)
            val exception = result.exceptionOrNull()
            assertTrue(exception is TaskSyncException.Permanent)
            assertEquals(code, (exception as TaskSyncException.Permanent).statusCode)
            assertTrue(fakeConnection?.wasDisconnected == true)
        }
    }

    @Test
    fun syncTask_networkTimeout_returnsRetryableFailure() = runBlocking {
        var fakeConnection: FakeSyncHttpURLConnection? = null
        val timeoutException = SocketTimeoutException("Read timed out")

        val client = TaskSyncApiClient(
            baseUrl = "http://127.0.0.1:8080",
            connectTimeoutMs = 1000,
            readTimeoutMs = 1000,
            connectionFactory = { url ->
                FakeSyncHttpURLConnection(
                    url = url,
                    statusCode = HttpURLConnection.HTTP_OK,
                    responseCodeException = timeoutException
                ).also { fakeConnection = it }
            }
        )

        val result = client.syncTask(testTask)

        assertTrue(result.isFailure)
        val exception = result.exceptionOrNull()
        assertTrue(exception is TaskSyncException.Retryable)
        assertTrue(fakeConnection?.wasDisconnected == true)
    }

    @Test
    fun syncTask_invalidAcknowledgementClientIdOrRevision_returnsRetryableFailure() = runBlocking {
        val invalidResponseJson = """{"clientId":"wrong-client-id-uuid","revision":1,"status":"SYNCED"}"""
        var fakeConnection: FakeSyncHttpURLConnection? = null

        val client = TaskSyncApiClient(
            baseUrl = "http://127.0.0.1:8080",
            connectionFactory = { url ->
                FakeSyncHttpURLConnection(
                    url = url,
                    statusCode = HttpURLConnection.HTTP_OK,
                    responseBody = invalidResponseJson
                ).also { fakeConnection = it }
            }
        )

        val result = client.syncTask(testTask)

        assertTrue(result.isFailure)
        val exception = result.exceptionOrNull()
        assertTrue(exception is TaskSyncException.Retryable)
        assertTrue(fakeConnection?.wasDisconnected == true)
    }

    @Test
    fun syncTask_stableClientIdAndRevisionAcrossRetries_verified() = runBlocking {
        val capturedUrls = mutableListOf<String>()
        val capturedBodies = mutableListOf<String>()
        val responseJson = """{"clientId":"550e8400-e29b-41d4-a716-446655440000","revision":1,"status":"SYNCED"}"""

        val client = TaskSyncApiClient(
            baseUrl = "http://127.0.0.1:8080",
            connectionFactory = { url ->
                capturedUrls.add(url.toString())
                FakeSyncHttpURLConnection(
                    url = url,
                    statusCode = HttpURLConnection.HTTP_OK,
                    responseBody = responseJson,
                    bodyCapture = { body -> capturedBodies.add(body) }
                )
            }
        )

        client.syncTask(testTask)
        client.syncTask(testTask)

        assertEquals(2, capturedUrls.size)
        assertEquals("http://127.0.0.1:8080/tasks/550e8400-e29b-41d4-a716-446655440000", capturedUrls[0])
        assertEquals("http://127.0.0.1:8080/tasks/550e8400-e29b-41d4-a716-446655440000", capturedUrls[1])

        assertEquals(2, capturedBodies.size)
        assertTrue(capturedBodies[0].contains("550e8400-e29b-41d4-a716-446655440000"))
        assertTrue(capturedBodies[0].contains("\"revision\":1"))
        assertEquals(capturedBodies[0], capturedBodies[1])
    }
}

private class FakeSyncHttpURLConnection(
    url: URL,
    private val statusCode: Int,
    private val responseBody: String = "",
    private val errorBody: String = "",
    private val responseCodeException: IOException? = null,
    private val bodyCapture: ((String) -> Unit)? = null
) : HttpURLConnection(url) {

    var wasDisconnected = false
        private set

    private val requestOutputStream = object : ByteArrayOutputStream() {
        override fun close() {
            super.close()
            bodyCapture?.invoke(toString(Charsets.UTF_8.name()))
        }
    }

    override fun connect() {
        connected = true
    }

    override fun disconnect() {
        wasDisconnected = true
        connected = false
    }

    override fun usingProxy(): Boolean = false

    override fun getOutputStream(): OutputStream = requestOutputStream

    override fun getResponseCode(): Int {
        responseCodeException?.let { throw it }
        return statusCode
    }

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
