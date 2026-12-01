package com.example.employeetaskmanager

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

sealed class TaskSyncException(message: String) : Exception(message) {
    class Retryable(message: String, val statusCode: Int? = null) : TaskSyncException(message)
    class Permanent(message: String, val statusCode: Int) : TaskSyncException(message)
}

data class TaskSyncResponseDto(
    val clientId: String,
    val revision: Long,
    val status: String = "SYNCED"
)

class TaskSyncApiClient(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val connectTimeoutMs: Int = 5_000,
    private val readTimeoutMs: Int = 5_000,
    private val connectionFactory: (URL) -> HttpURLConnection = { url ->
        url.openConnection() as HttpURLConnection
    }
) {

    suspend fun syncTask(task: TaskEntity): Result<TaskSyncResponseDto> = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null

        try {
            val url = URL("$baseUrl/tasks/${task.clientId}")
            connection = connectionFactory(url).apply {
                requestMethod = "PUT"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }

            val requestBody = JSONObject().apply {
                put("clientId", task.clientId)
                put("title", task.title)
                put("completed", task.isCompleted)
                put("priority", task.priority)
                put("updatedAt", task.updatedAt)
                put("revision", task.revision)
            }.toString()

            connection.outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write(requestBody)
                writer.flush()
            }

            val responseCode = connection.responseCode

            if (responseCode in 200..299) {
                val responseBody = connection.inputStream.bufferedReader(Charsets.UTF_8).use {
                    it.readText()
                }

                val responseJson = if (responseBody.isNotBlank()) JSONObject(responseBody) else JSONObject()
                val responseClientId = responseJson.optString("clientId", "")
                val responseRevision = responseJson.optLong("revision", -1L)
                if (responseClientId != task.clientId || responseRevision != task.revision) throw IOException("Invalid sync acknowledgement")
                val responseStatus = responseJson.optString("status", "SYNCED")

                Result.success(
                    TaskSyncResponseDto(
                        clientId = responseClientId,
                        revision = responseRevision,
                        status = responseStatus
                    )
                )
            } else if (responseCode == 408 || responseCode == 429 || responseCode in 500..599) {
                val errorBody = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                Result.failure(
                    TaskSyncException.Retryable(
                        "Retryable HTTP error $responseCode: $errorBody",
                        statusCode = responseCode
                    )
                )
            } else {
                val errorBody = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                Result.failure(
                    TaskSyncException.Permanent(
                        "Permanent HTTP error $responseCode: $errorBody",
                        statusCode = responseCode
                    )
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ioe: IOException) {
            Result.failure(TaskSyncException.Retryable("Network I/O error: ${ioe.localizedMessage}"))
        } catch (e: Exception) {
            Result.failure(TaskSyncException.Permanent("Unexpected error: ${e.localizedMessage}", statusCode = -1))
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "http://127.0.0.1:8080"
    }
}
