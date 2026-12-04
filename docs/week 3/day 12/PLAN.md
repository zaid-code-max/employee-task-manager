# Week 3 - Day 12 (Wednesday)
## Coroutines and UI State

## Expected Behaviour
- UI remains responsive during slow API requests.
- Single UiState for Loading, Data, Empty and Error.
- Repeated Complete taps do not cause duplicate actions.
- Obsolete screen-bound operations are cancelled.
- Task state survives screen rotation.
- Lifecycle-aware Flow and StateFlow collection.

## Failure Scenarios
- Slow API response (5-10 seconds).
- Repeated Complete button taps.
- Device rotation during loading.
- Navigate away and return.
- Stale API responses.

## Acceptance Criteria
- No frozen UI.
- No duplicate submissions.
- No stale state updates.
- Document two concurrency tests.
- Cursor proposal and Codex race-condition review.

## Constraints
- Preserve Tuesday functionality.
- Follow PPT slides 10 and 11 only.
- No commit or push today.
