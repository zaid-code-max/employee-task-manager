package com.example.employeetaskmanager

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "api_cache_metadata")
data class ApiCacheMetadataEntity(
    @PrimaryKey val key: String = METADATA_KEY,
    val lastFetchedAt: Long = System.currentTimeMillis(),
    val isInitialized: Boolean = true
) {
    companion object {
        const val METADATA_KEY = "api_cache_metadata_key"
    }
}
