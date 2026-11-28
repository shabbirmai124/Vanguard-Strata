# ADR-003: Canonical Length-Prefixed SHA-256 Ledger Chaining

## Status
Accepted

## Context
Civil infrastructure inspection logs serve as compliance and structural safety audit trails. Cryptographic hashes must reproduce identically across Kotlin/JVM (Ktor server and Compose Desktop) and Android runtime environments, and photo integrity verification must not exhaust heap memory on field devices or server workers.

## Decision
- Implement `LedgerHasher` in the pure-Kotlin `:strata-contracts` module using Okio `ByteString.encodeUtf8().sha256().hex()` and Okio `HashingSink` over fixed `8 KB` (`8,192` byte) buffers.
- Canonicalize every inspection record into a deterministic pipe-delimited string (`buildCanonicalPayload`):
  - Wrap variable-length string identifiers and nested sections using `lengthPrefixed(value)` (`"${value.length}:$value"`) to prevent delimiter injection.
  - Sort `checklistAnswers` by `questionId` and `pins` by `pinId`.
  - Round coordinates to 6 decimals, normalized blueprint ratios to 4 decimals, and physical metrics (`crackWidthMm`, `tiltAngleDegrees`, `peakVibrationHz`) to 2 decimals using deterministic integer rounding (`formatFixed`) rather than locale-dependent `String.format`.
  - Chain each record's `previousRecordHash` strictly to the prior block's `recordHash` starting from `GENESIS_HASH` (`64` zeros).
- Enforce upload parity via the `X-Content-SHA256` header (`POST /api/v1/media/upload`): the Ktor server hashes incoming multipart streams directly to disk and returns `HTTP 422` if the digest mismatches before inserting metadata or accepting ledger commits that reference the photo digest.

## Consequences
- Any single-bit mutation in GPS coordinates, severity, checklist answers, pin notes, or defect photo bytes breaks hash verification during `POST /api/v1/ledger/sync` (`HTTP 422`) and `CommandCenterViewModel` chain audits.
- Because the canonical payload format is tightly coupled to digest outputs, structural changes to hashed fields require introducing a versioned payload format.
