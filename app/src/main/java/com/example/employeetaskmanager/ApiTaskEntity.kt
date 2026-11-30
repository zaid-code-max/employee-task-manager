package com.example.employeetaskmanager

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "api_tasks")
data class ApiTaskEntity(
    @PrimaryKey
    val remoteId: Long,
    val userId: Int,
    val title: String,
    val completed: Boolean
) {
    fun toDto(): ApiTaskDto = ApiTaskDto(
        userId = userId,
        id = remoteId,
        title = title,
        completed = completed
    )
}

fun ApiTaskDto.toEntity(): ApiTaskEntity = ApiTaskEntity(
    remoteId = id,
    userId = userId,
    title = title,
    completed = completed
)
