# Employee Task Manager

Offline-first Android task management application built using Kotlin, Native XML, MVVM and Repository architecture.

## Features
- Task creation, priority, completion and deletion.
- Task filters and dashboard statistics.
- Room database persistence.
- API task retrieval and offline caching.
- Background synchronization using WorkManager.
- Automatic retry and interrupted sync recovery.
- Stable UUID and revision-based duplicate prevention.
- Manual Refresh Tasks and Refresh Sync controls.

## Technology Stack
- Kotlin and Native XML
- Room 2.8.5 (database schema version 7)
- WorkManager 2.10.5
- Coroutines and StateFlow
- AGP 9.5.2
- Min SDK 24, Target and Compile SDK 37
- Node.js Mock API

## Build and Run

Use Android Studio with the configured Gradle JDK and Android SDK 37.

Run from the project root in PowerShell.

### Start Mock API

    node mock-api/server.js

Keep the server running in a separate terminal.

### Connect Android Device

    $adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
    & $adb reverse tcp:8080 tcp:8080

### Build and Install

    .\gradlew.bat :app:assembleDebug
    .\gradlew.bat :app:installDebug

APK: app/build/outputs/apk/debug/app-debug.apk

## Testing

    .\gradlew.bat testDebugUnitTest
    .\gradlew.bat connectedDebugAndroidTest
    node --test mock-api/server.test.js

Use a dedicated test emulator for instrumentation tests.

## Verified Results
- Unit tests: 35/35 passed.
- Instrumentation tests: 23/23 passed.
- Node.js: 3 independent test cases passed.
- Debug APK built and installed successfully.

## Known Limitations
- Server-side deletion synchronization is not implemented.
- Additional synchronization regression coverage is recommended.

## Documentation
- [Architecture](docs/ARCHITECTURE.md)
- [Development Plan](docs/DEVELOPMENT_PLAN.md)
- [Current Status](docs/CURRENT_STATUS.md)
- [Debugging Log](docs/DEBUGGING_LOG.md)
- [Test Report](docs/TEST_REPORT.md)
- [Offline Sync Diagram](docs/diagrams/offline-sync.mmd)
- [Friday Report](docs/week%203/day%2014/report.md)
- [Codex Review](docs/week%203/day%2014/CODEX_REVIEW.md)
