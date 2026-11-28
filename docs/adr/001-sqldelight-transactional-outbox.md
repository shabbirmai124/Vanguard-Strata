# ADR-001: SQLDelight Transactional Outbox with Explicit Upserts

## Status
Accepted

## Context
Field engineers inspect viaduct pier caps, bored tunnels, and dam galleries with intermittent or absent cellular service. If UI ViewModels held network responses directly or lost uncommitted edits on Android OS process death, structural defect pins and photographic evidence would be silently dropped. In addition, SQLite's `INSERT OR REPLACE` behaves as `DELETE` followed by `INSERT`, which triggers `ON DELETE CASCADE` on child foreign keys when `PRAGMA foreign_keys = ON` is enforced.

## Decision
- Enforce SQLDelight (`StrataDatabase` / `StrataLedger.sq`) as the strict Single Source of Truth across Android and Desktop terminals; UI state flows solely from reactive SQLDelight `Flow` queries.
- Auto-save active inspection state (`DRAFT` rows in `LocalInspectionEntity`, `LocalDefectPinEntity`, and `MediaUploadQueueEntity`) every `300 ms` via `Flow.debounce(300)` in `ActiveInspectionCoordinator`.
- Replace `INSERT OR REPLACE` on parent tables (`CachedStructureEntity`, `LocalInspectionEntity`, `MediaUploadQueueEntity`) with `INSERT OR IGNORE` followed by explicit `UPDATE` statements (`upsertStructureRow`, `upsertInspectionRow`, `upsertMediaQueueRow`) compatible with SQLite 3.18+ (Android API 26).
- Serialize outbox drainage inside `SyncEngine.flushOutbox()` using a single Kotlin `Mutex`, uploading queued media chunks before submitting the sealed inspection JSON payload.
- Run `PRAGMA quick_check` and `PRAGMA foreign_key_check` on driver initialization (`StrataDriverFactory`) to catch local database corruption prior to opening work queues.

## Consequences
- Child defect pins and resumable media upload states survive parent inspection updates, app restarts, and mid-upload tunnel blackouts without cascading deletion.
- Multi-statement upserts in `.sq` queries require explicit column alignment whenever schema columns change.
