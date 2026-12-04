# Week 3 Day 13 â€” Bug A Investigation Report: Duplicate Task After Retry

**Branch:** `feature/debugging-investigation`
**Target Defect:** Duplicate task creation upon network retry after server response timeout.
**Date:** 2 December 2026

---

### 1. Verification of Mock Server & ADB Connectivity
- **Mock Server Endpoint:** `http://127.0.0.1:8080/health` â†’ `{"status": "ok"}`
- **ADB Reverse Port Forwarding:** `adb reverse tcp:8080 tcp:8080` active on connected device `82ac82ae` (OPPO CPH1877).

---

### 2. Fault Injection & Test Procedure
1. Armed the mock API server via `POST http://127.0.0.1:8080/test/timeout-next` (`armed: true`, `delayMs: 15000`).
2. Added task on the device.
3. Observed `TaskSyncWorker` sending `PUT /tasks/c2fb1291-f906-47d0-b864-ad069d9b1485` with `revision = 1`.
4. Mock server saved task `c2fb1291-f906-47d0-b864-ad069d9b1485` to `mock-api/data/tasks.json` and triggered the armed response delay of 15,000 ms.
5. Client read timeout triggered at 5,000 ms (`readTimeoutMs = 5000`), raising a `SocketTimeoutException`.
6. WorkManager caught the exception, reverted task state to `PENDING` in Room, and requested `Result.retry()`.
7. WorkManager executed retry after 30 seconds (`11:50:44`), re-sending `PUT /tasks/c2fb1291-f906-47d0-b864-ad069d9b1485` with the **SAME client ID** (`c2fb1291-f906-47d0-b864-ad069d9b1485`) and `revision = 1`.
8. Mock server recognized the identical payload, logged `REPLAY`, and returned `200 OK` without creating a duplicate task entry.

---

### 3. Actual Captured Evidence (Observed vs Inferred)

#### A. Mock Server Logs (Observed Output from `node mock-api/server.js`):
```text
Mock sync API: http://127.0.0.1:8080 (tasks=12)
SAVED c2fb1291-f906-47d0-b864-ad069d9b1485 revision=1
TEST: response delayed after save c2fb1291-f906-47d0-b864-ad069d9b1485
SAVED 8c2a3b70-3544-4b07-9775-66a4c77352b5 revision=1
SAVED 79f59093-f13f-44c5-9734-0933c407ea8a revision=1
REPLAY c2fb1291-f906-47d0-b864-ad069d9b1485 revision=1
SAVED 86dbcdd7-112d-47f2-a406-9d7147ad1c79 revision=1
```

#### B. Server Database Record Count (`mock-api/data/tasks.json`):
- **Tested Client ID:** `c2fb1291-f906-47d0-b864-ad069d9b1485`
- **Record Count in `tasks.json`:** **1** (Exactly one object exists for `c2fb1291-f906-47d0-b864-ad069d9b1485`; zero duplicate records created).

#### C. Client ID and Revision Verification:
- **Client ID:** `c2fb1291-f906-47d0-b864-ad069d9b1485` (Stable UUID generated via `UUID.randomUUID().toString()`).
- **Revision:** `revision = 1` (Maintained across retry attempt).

#### D. Room Database Sync State Transitions:
- **State during initial request:** `SYNCING`
- **State on timeout exception:** Reverted to `PENDING`
- **State on successful replay:** Updated to `SYNCED`

#### E. Timestamps & Logcat Execution Log:
```text
12-02 11:50:08.920 D TaskSyncWorker: Starting TaskSyncWorker execution
12-02 11:50:09.006 D TaskSyncWorker: Found 3 pending tasks to synchronize
12-02 11:50:14.052 W TaskSyncWorker: Transient sync failure for task c2fb1291-f906-47d0-b864-ad069d9b1485: Network I/O error: timeout
12-02 11:50:14.154 W TaskSyncWorker: TaskSyncWorker completed with transient failures; requesting retry
12-02 11:50:44.283 D TaskSyncWorker: Starting TaskSyncWorker execution
12-02 11:50:44.295 D TaskSyncWorker: Found 2 pending tasks to synchronize
12-02 11:50:44.340 D TaskSyncWorker: Task c2fb1291-f906-47d0-b864-ad069d9b1485 successfully marked SYNCED
12-02 11:50:44.375 D TaskSyncWorker: TaskSyncWorker completed all task synchronizations successfully
```

---

### 4. Observed Evidence vs. Inferred Behavior

* **Observed Evidence:**
  - `SAVED` log followed by `TEST: response delayed` and `REPLAY` log in node server output.
  - Logcat timestamp `11:50:14.052` showing 5-second read timeout exception on task `c2fb1291-f906-47d0-b864-ad069d9b1485`.
  - Logcat timestamp `11:50:44.340` showing successful `SYNCED` transition after 30-second WorkManager retry.
  - Server JSON file `mock-api/data/tasks.json` containing exactly one object key for `c2fb1291-f906-47d0-b864-ad069d9b1485`.

* **Inferred Behavior:**
  - If the application had generated a new client ID on retry or called a non-idempotent `POST /tasks` endpoint, the server would have created a duplicate record with a new key in `tasks.json`.
  - By using stable client UUIDs (`clientId`) and `PUT /tasks/{clientId}` idempotency semantics, duplicate creation is completely prevented.

---

### 5. Summary & Compliance
- **Source Code:** Unchanged.
- **Task Data:** Preserved intact.
- **Git State:** Uncommitted / unpushed as requested.
