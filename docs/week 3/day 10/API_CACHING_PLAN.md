# Employee Task Manager — API Offline Caching Plan & Implementation (Step 7B)

## 1. Overview
This document records the completed API offline caching implementation for Week 3 Day 10 Step 7B.
Remote API task payloads fetched from `https://jsonplaceholder.typicode.com/todos` are cached locally in a separate, isolated Room table (`api_tasks`) with cache metadata (`api_cache_metadata`), providing offline availability while preventing local/remote ID collisions.

---

## 2. Room Schema Version 6 Additions
- **`ApiTaskEntity` (`api_tasks` table):**
  - `remoteId` (`Long`, Primary Key)
  - `userId` (`Int`)
  - `title` (`String`)
  - `completed` (`Boolean`)
- **`ApiCacheMetadataEntity` (`api_cache_metadata` table):**
  - `key` (`String`, Primary Key, default `"api_cache_metadata_key"`)
  - `lastFetchedAt` (`Long`)
  - `isInitialized` (`Boolean`, default `true`)

---

## 3. Migration SQL (`MIGRATION_5_6`)
```sql
CREATE TABLE IF NOT EXISTS `api_tasks` (`remoteId` INTEGER NOT NULL, `userId` INTEGER NOT NULL, `title` TEXT NOT NULL, `completed` INTEGER NOT NULL, PRIMARY KEY(`remoteId`));
CREATE TABLE IF NOT EXISTS `api_cache_metadata` (`key` TEXT NOT NULL, `lastFetchedAt` INTEGER NOT NULL, `isInitialized` INTEGER NOT NULL, PRIMARY KEY(`key`));
```

---

## 4. Single Source of Truth & Snapshot Flow
- `ApiTaskDao` uses a single SQL `LEFT JOIN` query (`getRawCacheRows`) mapped to `ApiTaskCacheSnapshot`.
- `TaskRepository.apiCacheSnapshot` exposes `Flow<ApiTaskCacheSnapshotDto>` to `TaskViewModel`.
- `TaskViewModel.apiTaskState` combines `apiCacheSnapshot` with network loading and error states to drive `TaskDetailsActivity` UI.
- Atomic cache replacement: `ApiTaskDao.replaceApiTasksWithMetadata` executes `clearApiTasks()`, `insertApiTasks()`, and `setCacheMetadata()` in a single Room `@Transaction`.

---

## 5. Verification
- **Unit Tests:** 25/25 passed (`.\gradlew.bat :app:testDebugUnitTest`).
- **Instrumentation Tests:** 10/10 passed on physical device CPH1877 (`.\gradlew.bat :app:connectedDebugAndroidTest`).
- **Generated Schema:** `app/schemas/com.example.employeetaskmanager.AppDatabase/6.json`.
