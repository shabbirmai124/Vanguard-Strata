# Vanguard Strata

Vanguard Strata is a distributed, offline-first structural telemetry and civil infrastructure inspection suite written completely in Pure Kotlin across server, shared domain logic, Android field terminal, and Compose Desktop command center.

I built this platform to solve four engineering problems that make or break industrial field software over unstable cellar, bridge-soffit, and tunnel cellular links: unreliable outbox synchronization with resumable photo transfers, concurrent multi-engineer editing without Last-Write-Wins overwrites, deterministic tamper-evident SHA-256 hash chaining, and real-time hardware accelerometer processing without UI frame drops.

---

## System Architecture

```mermaid
flowchart LR
    subgraph Android["Android Field Terminal (:strata-android-app)"]
        Sensor["AndroidStructuralSensorManager\n(TYPE_ACCELEROMETER / Lifecycle-Gated)"]
        Cam["AndroidCameraMediaBridge\n(CameraX + 2048px Downsample + Okio SHA-256)"]
        Worker["OutboxSyncWorker\n(WorkManager NetworkType.CONNECTED)"]
    end

    subgraph SharedClient["Compose Multiplatform Client (:strata-terminal-client)"]
        UI["composeApp\n(8 Field Screens + 4 Desktop Views)"]
        Tel["core-telemetry\n(alpha=0.85 Gravity Filter + 120-Sample Ring)"]
        Sync["core-sync\n(Mutex Outbox + Capped Exp Backoff w/ Jitter)"]
        Net["core-network\n(Ktor Client + Single-Flight 401 Mutex Refresh)"]
        DB["core-database\n(SQLDelight SSOT + PRAGMA quick_check)"]
    end

    subgraph Contracts["Pure Kotlin Domain (:strata-contracts)"]
        Hasher["LedgerHasher\n(Length-Prefixed SHA-256 + 8KB Stream Hash)"]
        Validator["InspectionValidator & Value Classes"]
    end

    subgraph Backend["Ktor Engine Server (:strata-engine-server)"]
        Routes["Ktor Netty + Bearer HS256 JWT + CallId"]
        Exposed["Exposed DSL + HikariCP\n(Pure Kotlin SchemaMigrationRunner)"]
        Vault["MediaStorageService\n(8KB Streaming X-Content-SHA256 Check)"]
        Hub["TelemetryHub\n(/ws/v1/command-stream 15s Ping)"]
    end

    Sensor --> Tel
    Cam --> UI
    Worker --> Sync
    UI --> DB
    DB --> Sync
    Sync --> Net
    Net <-->|HTTP/WS + JSON| Routes
    Contracts --> SharedClient
    Contracts --> Backend
    Routes --> Exposed
    Routes --> Vault
    Routes --> Hub
```

### Offline Sync & Optimistic Locking Sequence (HTTP 409)

```mermaid
sequenceDiagram
    participant Field as Field Terminal (SQLDelight SSOT)
    participant Sync as SyncEngine (Mutex)
    participant API as Ktor Server (/api/v1)
    participant WS as Command Center (/ws/v1/command-stream)

    Field->>Field: Debounce 300ms DRAFT -> Seal SHA-256 block
    Sync->>API: POST /api/v1/media/upload (8KB stream + X-Content-SHA256)
    API-->>Sync: 201 Created (verified digest)
    Sync->>API: POST /api/v1/ledger/sync (version = v+1, prevHash)
    alt Version matches authoritative_version + 1
        API-->>Sync: 200 OK (committed block)
        Sync->>Field: Mark SYNCED & update structure tip hash
        API-->>WS: Broadcast TelemetryEnvelope
    else Concurrent colleague committed first (version mismatch)
        API-->>Sync: 409 Conflict (ConflictResponse w/ server record)
        Sync->>Field: Persist CONFLICT_DETECTED + serverConflictPayloadJson
        Field->>Field: 3-Way Merge (additive defect pin union) -> re-hash & re-queue
    end
```

---

## Module Structure

| Module | Responsibility |
| :--- | :--- |
| `build-logic/` | Custom Gradle Kotlin DSL convention plugins (`strata.kmp.library`, `strata.compose.feature`, `strata.ktor.server`, `strata.detekt`) |
| `:strata-contracts` | Shared `@Serializable` DTOs, polymorphic checklist schemas, `@JvmInline value class` types, `LedgerHasher`, `InspectionValidator`, `StrataClock` |
| `:strata-engine-server` | Ktor Netty API server, pure-Kotlin HS256 JWT + token-family reuse revocation, Okio PBKDF2 password hashing, Exposed DSL + HikariCP, pure-Kotlin `SchemaMigrationRunner`, 8 KB streaming media vault, `/ws/v1/command-stream`, `/health/live`, `/health/ready` |
| `:strata-terminal-client:core-model` | Client domain models (`CachedStructure`, `DraftInspectionPayload`, `LocalInspection`, `CredentialStore`, `SyncBannerStatus`) |
| `:strata-terminal-client:core-database` | SQLDelight schema (`StrataLedger.sq`), SQLite 3.18+ safe `INSERT OR IGNORE` + `UPDATE` queries, `PRAGMA quick_check` / `foreign_key_check`, `LocalLedgerRepository` |
| `:strata-terminal-client:core-network` | Platform credential vaults (`AndroidKeystoreCredentialStore`, `DesktopEncryptedCredentialStore`), single-flight 401 token refresher (`Mutex`), streaming file upload & WebSocket reconnect loop |
| `:strata-terminal-client:core-sync` | `SyncEngine` serialized outbox drainage, resumable pre-upload ordering, capped exponential backoff (`2s..300s`, 50%-100% jitter) |
| `:strata-terminal-client:core-telemetry` | Low-pass gravity filter (`alpha = 0.85`), Exynos `timestampNanos <= 0` wake-up guard, `120`-sample primitive circular ring buffer, tare calibration, JVM vector-flattened media bridge |
| `:strata-terminal-client:core-designsystem` | Utilitarian dark obsidian palette (`#0B0F19`, `#111827`, `#262C36`, `#F59E0B`), tabular monospace typography, hoisted-`Path` oscilloscope canvas, normalized `0.5x-8.0x` zoom/pan `BlueprintPinCanvas` |
| `:strata-terminal-client:composeApp` | Shared 8-screen Android/Field UI + 4-view Desktop Command Center (`LiveOperationsBoard`, `BlueprintHeatmapView`, `LedgerAuditConsole`, `StructureSchemaBuilderView`, keyboard tabs `1..4`) |
| `:strata-android-app` | Thin Android application host binding `AndroidStructuralSensorManager`, CameraX `AndroidCameraMediaBridge`, WorkManager `OutboxSyncWorker`, and `Lifecycle.State.STARTED` sensor collection |

---

## Quick Start

### Prerequisites
- **JDK 21** (Temurin or Android Studio JBR)
- **Android SDK Platform 37** (`compileSdk = 37` in `gradle.properties`) for full multi-target builds
- **Docker** (optional, for running server + PostgreSQL 16 via Docker Compose)

### 1. Start the Ktor Backend Server

Without PostgreSQL configured, the server boots directly on an embedded PostgreSQL-compatibility H2 database (`./strata-local-db`), runs pure-Kotlin SQL migrations (`V1` and `V2`), and seeds demo accounts and structures (`BR-204`, `TN-09`, `BR-118`):

```bash
./gradlew :strata-engine-server:run
```

Linux/macOS or Windows PowerShell (if your default PATH JDK differs from 21, point `JAVA_HOME` to JDK 21):

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat :strata-engine-server:run
```

To run Ktor + PostgreSQL 16 together via containers:

```bash
docker compose up --build
```

### 2. Launch the Desktop Command Center & Field Terminal

```bash
./gradlew :strata-terminal-client:run
```

- Connect to a running local server on `http://localhost:8080`, or set `STRATA_SERVER_URL`.
- **Keyboard shortcuts in Command Center:** press `1` (Live Operations), `2` (Blueprint Heatmap), `3` (Ledger Audit Console), `4` (Schema Builder).
- **Seeded credentials:**
  - Field Inspector: `inspector@vanguard-strata.io` / `StrataField#2026`
  - Chief Supervisor: `supervisor@vanguard-strata.io` / `StrataCommand#2026`
- **Offline Sandbox Mode:** click **Launch Field Terminal Sandbox (Offline)** or **Launch Command Center Sandbox** on the sign-in screen to populate realistic local seed structures and explore the entire app without running the backend.

### 3. Build the Android Field Terminal APK

```bash
./gradlew :strata-android-app:assembleDebug
```

Point Android Emulator to `http://10.0.2.2:8080` (default) or test completely offline in sandbox mode.

### 4. Run All Verification Checks

```bash
./gradlew check :strata-android-app:assembleDebug :strata-terminal-client:composeApp:createDistributable :strata-engine-server:installDist --no-daemon
```

---

## Architecture Decision Records

- [ADR-001: SQLDelight Transactional Outbox with Explicit Upserts](docs/adr/001-sqldelight-transactional-outbox.md)
- [ADR-002: Optimistic Concurrency Control (HTTP 409) and 3-Way Field Merge](docs/adr/002-optimistic-locking-409-three-way-merge.md)
- [ADR-003: Canonical Length-Prefixed SHA-256 Ledger Chaining](docs/adr/003-canonical-string-sha256-hash-chaining.md)
- [ADR-004: Low-Pass Gravity Isolation and Lifecycle-Gated 60Hz Telemetry](docs/adr/004-low-pass-gravity-isolation-60hz-telemetry.md)

---

## Engineering Trade-offs & Future Work

- **Custom HS256 JWT + Pure Kotlin Migration Runner vs. Managed Identity/Flyway:** Implementing HS256 signing, token-family refresh reuse revocation, Okio PBKDF2 hashing, and atomic JDBC schema migrations directly in Kotlin kept the dependency graph lightweight and completely auditable without pulling enterprise auth frameworks or Java reflection libraries. The trade-off is that deploying against multi-region SSO/OIDC enterprise tenants later will require adding an external JWKS verifier in `AuthService`.
- **Single-Stream `Mutex` Outbox vs. Parallel File Sharding:** `SyncEngine` serializes outbox drainage behind one `Mutex` and uploads queued photos sequentially per inspection before committing the ledger JSON record. This guarantees strict cryptographic `previousRecordHash` chaining per structure, at the cost of slower bulk photo throughput on high-bandwidth links compared to bounded per-structure worker pools.
- **Zero-Crossing Vibration Estimator vs. Full FFT Spectrum:** `StructuralSignalProcessor` tracks dominant axis zero-crossings inside a `120`-sample primitive circular buffer with `alpha = 0.85` low-pass gravity removal. That executes cleanly in bounded allocation at `SENSOR_DELAY_GAME`, though resolving multi-harmonic bridge stay-cable resonances simultaneously would warrant adding a radix-2 FFT stage over a longer sample window.
- **Byte-Range Resumable Media Extension:** Currently `SyncEngine` tracks `MediaUploadStatus` per photo pin in SQLDelight so interrupted inspection batches resume on remaining unuploaded photos without re-uploading completed ones, backed by `8 KB` server streaming SHA-256 verification. Supporting partial `Content-Range` chunk resumption within a single oversized photo file over ultra-slow 2G tunnel repeaters is a natural next step.
- **Integration Testing Profile in Local Sandbox Environments:** Server integration suites run via Ktor `testApplication` over H2 configured in `MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH`, while `docker-compose.yml` configures PostgreSQL 16 natively (`org.postgresql.Driver`). Running Testcontainers `PostgreSQLContainer` in CI with Docker available exercises the exact Postgres JDBC driver paths end-to-end.
