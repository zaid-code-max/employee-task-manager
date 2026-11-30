package com.example.employeetaskmanager

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class ApiTaskCacheSnapshot(
    val tasks: List<ApiTaskEntity>,
    val metadata: ApiCacheMetadataEntity?
)

data class ApiTaskCacheRow(
    val remoteId: Long?,
    val userId: Int?,
    val title: String?,
    val completed: Boolean?,
    val metaKey: String?,
    val lastFetchedAt: Long?,
    val isInitialized: Boolean?
)

@Dao
interface ApiTaskDao {

    @Query("SELECT * FROM api_tasks ORDER BY remoteId ASC")
    fun getAllApiTasks(): Flow<List<ApiTaskEntity>>

    @Query("SELECT * FROM api_cache_metadata WHERE `key` = :key LIMIT 1")
    fun getCacheMetadata(key: String = ApiCacheMetadataEntity.METADATA_KEY): Flow<ApiCacheMetadataEntity?>

    @Query("""
        SELECT
            t.remoteId AS remoteId,
            t.userId AS userId,
            t.title AS title,
            t.completed AS completed,
            m.`key` AS metaKey,
            m.lastFetchedAt AS lastFetchedAt,
            m.isInitialized AS isInitialized
        FROM api_cache_metadata m
        LEFT JOIN api_tasks t ON 1=1
        WHERE m.`key` = :key
        ORDER BY t.remoteId ASC
    """)
    fun getRawCacheRows(key: String = ApiCacheMetadataEntity.METADATA_KEY): Flow<List<ApiTaskCacheRow>>

    fun getApiCacheSnapshot(key: String = ApiCacheMetadataEntity.METADATA_KEY): Flow<ApiTaskCacheSnapshot> {
        return getRawCacheRows(key).map { rows ->
            if (rows.isEmpty()) {
                ApiTaskCacheSnapshot(emptyList(), null)
            } else {
                val firstRow = rows.first()
                val metadata = if (firstRow.metaKey != null) {
                    ApiCacheMetadataEntity(
                        key = firstRow.metaKey,
                        lastFetchedAt = firstRow.lastFetchedAt ?: 0L,
                        isInitialized = firstRow.isInitialized ?: false
                    )
                } else null

                val tasks = rows.mapNotNull { row ->
                    if (row.remoteId != null && row.userId != null && row.title != null && row.completed != null) {
                        ApiTaskEntity(
                            remoteId = row.remoteId,
                            userId = row.userId,
                            title = row.title,
                            completed = row.completed
                        )
                    } else null
                }

                ApiTaskCacheSnapshot(tasks, metadata)
            }
        }
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertApiTasks(tasks: List<ApiTaskEntity>)

    @Query("DELETE FROM api_tasks")
    suspend fun clearApiTasks()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setCacheMetadata(metadata: ApiCacheMetadataEntity)

    @Transaction
    suspend fun replaceApiTasksWithMetadata(
        tasks: List<ApiTaskEntity>,
        metadata: ApiCacheMetadataEntity = ApiCacheMetadataEntity()
    ) {
        clearApiTasks()
        insertApiTasks(tasks)
        setCacheMetadata(metadata)
    }
}
