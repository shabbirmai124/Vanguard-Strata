# ADR-002: Optimistic Concurrency Control (HTTP 409) and 3-Way Field Merge

## Status
Accepted

## Context
Multiple civil engineers frequently inspect different spans or segments of the same asset concurrently while offline. Applying a naive Last-Write-Wins overwrite on reconnection would silently erase colleague hazard flags, crack width measurements, or critical defect pins committed earlier to the ledger.

## Decision
- Tag each `StructureSummary` and `InspectionLedgerRecord` with an authoritative monotonic `version` integer on the Ktor backend (`structures.authoritative_version`).
- Guard `POST /api/v1/ledger/sync` inside an Exposed database transaction (`Connection.TRANSACTION_SERIALIZABLE` on H2 / PostgreSQL row locking semantics): the submitted `record.version` must equal `authoritative_version + 1` and `record.previousRecordHash` must equal `latest_record_hash`.
- On version or hash mismatch, abort the transaction without mutating server state and return `HTTP 409 Conflict` with a typed `ConflictResponse` carrying the authoritative competing `InspectionLedgerRecord`.
- On the client (`SyncEngine`), transition the local record to `SyncState.CONFLICT_DETECTED`, store the competing payload in `serverConflictPayloadJson`, and block silent retries until the operator resolves the diff in `OutboxConflictScreen` (`OutboxConflictViewModel`).
- Default pin conflict resolution to an additive union of local and colleague `DefectPin` lists, then re-hash and re-queue the merged revision against the updated server tip.

## Consequences
- Zero inspection findings can be silently overwritten by stale offline devices.
- Concurrent edits require an explicit human reconciliation step when inspectors target the exact same structure sequentially before syncing.
