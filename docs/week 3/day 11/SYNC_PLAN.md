# Day 11 - Background Sync Plan

## Implementation
- Stable UUID for each local task.
- Room-backed persistent sync queue.
- WorkManager with network constraints.
- Unique work and exponential backoff.
- Persistent mock API with idempotent uploads.

## Failure Handling
- Network failure: retain PENDING state.
- Timeout: retry using the same UUID.
- Process death: recover interrupted SYNCING tasks.
- Permanent failure: retain data without endless retries.
- Do not overwrite newer local changes.

## Acceptance Criteria
- Create three tasks offline.
- Restart app without losing tasks.
- Restore internet and verify automatic sync.
- Simulate timeout after server saves a task.
- Verify no duplicate server records.

## Constraints
- Preserve Monday and previous weeks functionality.
- No Git commit or push today.
