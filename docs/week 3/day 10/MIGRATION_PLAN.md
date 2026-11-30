# Employee Task Manager — Database Migration Plan (v4 to v5)

## 1. Executive Summary & Goal
This document defines the migration plan for upgrading Room database schema from **Version 4** to **Version 5** in the Employee Task Manager application (Week 3 Day 10).
The objective is to prepare local task entities for offline synchronization while preserving all existing user tasks and fields without data loss.

---

## 2. Target Schema Changes (Version 4 → Version 5)

### Existing Fields Preserved (v4 Baseline):
- `id` (`Long`, Primary Key, AutoGenerate)
- `title` (`String`, Non-null)
- `isCompleted` (`Boolean`, Non-null, Default `false`)
- `priority` (`String`, Non-null, Default `'Medium'`)

### New Fields Added for v5:
- `updatedAt` (`Long` / `INTEGER`, Non-null, Default `0`)
- `syncState` (`String` / `TEXT`, Non-null, Default `'PENDING'`)

### Migration SQL Strategy (`MIGRATION_4_5`):
```sql
ALTER TABLE tasks ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0;
ALTER TABLE tasks ADD COLUMN syncState TEXT NOT NULL DEFAULT 'PENDING';
```

---

## 3. Evaluation of Separate Room Cache Table for API Tasks
- **Problem Statement:** Remote REST API tasks (e.g. from `https://jsonplaceholder.typicode.com/todos`) use remote primary keys (`id: 1..200`) that collide with local auto-generated Room task IDs (`id: 1..N`).
- **Proposed Architecture:**
  - Keep `tasks` table as local source of truth for user-created/managed tasks.
  - Evaluate a separate `api_tasks` Room entity table (`ApiTaskEntity`) for cached remote payloads.
  - Mappers convert `ApiTaskDto → ApiTaskEntity` without writing into local `tasks` table, preventing ID collisions and isolating local offline mutations from server state.

---

## 4. Safe Database Backup & Rollback Strategy (Accounting for SQLite WAL Mode)
1. **SQLite WAL Mode Backup Consideration:** Room uses Write-Ahead Logging (WAL) mode by default, creating three files: `task_database`, `task_database-wal`, and `task_database-shm`. To perform a consistent file backup:
   - Execute `PRAGMA wal_checkpoint(FULL)` or close active Room database connections before copying.
   - Backup all three files (`task_database`, `task_database-wal`, `task_database-shm`) together.
2. **Rollback Execution:** If `MIGRATION_4_5` fails or Room throws `IllegalStateException` during schema validation, active Room connections are safely closed, and the backed-up database files are restored before re-opening without running unverified destructive resets.
3. **Validation Gate:** Room `exportSchema = true` generates schema JSON at `app/schemas/com.example.employeetaskmanager.AppDatabase/5.json` to perform automated schema diff validation.

---

## 5. Review of Existing Migrations in `AppDatabase.kt`
- `MIGRATION_1_2` & `MIGRATION_1_4`: Added `priority` column with default `'Medium'`.
- `MIGRATION_2_3` & `MIGRATION_3_4`: Safe migration paths preserving historical schema continuity.
- `MIGRATION_4_5`: Adds `updatedAt` and `syncState` columns with defaults `0` and `'PENDING'`.

---

## 6. Acceptance Criteria for Migration
- [x] Existing v4 tasks survive upgrade to v5 with `updatedAt = 0` and `syncState = 'PENDING'`.
- [x] `id`, `title`, `isCompleted`, and `priority` values remain unchanged after migration.
- [x] Room schema validation succeeds against exported v5 JSON schema.
- [x] App launches smoothly after upgrade without throwing `IllegalStateException`.
