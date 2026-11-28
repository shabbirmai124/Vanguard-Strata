# Vanguard Strata

Vanguard Strata is a distributed, offline-first civil infrastructure inspection and structural telemetry platform written in 100% Pure Kotlin across backend server, shared contracts, Android field terminal, and Compose Desktop command center.

The platform addresses four core engineering requirements for industrial infrastructure inspection under intermittent bridge-soffit and sub-aqueous tunnel connectivity: resumable media-first outbox synchronization, optimistic concurrency control with three-way field merging, deterministic SHA-256 hash-chained audit ledgers, and lifecycle-gated 60 Hz accelerometer signal processing with zero-allocation Compose rendering.

---

## Feature Showcase (10 Core Platform Views)

### 1. Command Center Live Operations Board
![Command Center Live Operations Board](docs/images/01_command_center_ops_board.jpg)

Real-time multi-pane supervisor console streaming live field commits over `/ws/v1/command-stream` with 15-second WebSocket heartbeats. Includes regional corridor filters, authoritative version tracking across civil assets (`BR-204`, `TN-09`, `BR-118`), critical hazard alert banners with jump-to-pin routing, and an incoming telemetry ticker.

### 2. Field Blueprint Workspace & Normalized Defect Pinning
![Field Blueprint Workspace](docs/images/02_field_blueprint_workspace.jpg)

Viewport-independent vector blueprint viewer supporting `0.5x` to `8.0x` pinch-zoom and pan gestures. Every defect pin stores normalized `(0.000..1.000)` coordinates, editable millimeter crack width, structural notes, and toggleable historical inspection pin overlays backed by SQLDelight 300 ms debounced draft autosave.

### 3. Hardware Telemetry Suite (Inclinometer & 60 FPS Oscilloscope)
![Hardware Structural Telemetry Suite](docs/images/03_hardware_telemetry_suite.jpg)

Lifecycle-gated (`Lifecycle.State.STARTED`) hardware sensor suite implementing an `alpha = 0.85` low-pass gravity filter, `atan2` pitch/roll/tilt digital inclinometer with zero-surface tare calibration, and a high-pass linear vibration analyzer backed by a pre-allocated 120-sample circular buffer. Captures 3-second peak resonance bursts directly onto active defect pins and falls back cleanly to synthetic telemetry on sensorless emulators.

### 4. Optical Reticle & Vector Crack Markup Studio
![Optical Reticle & Crack Markup Studio](docs/images/04_crack_markup_studio.jpg)

Interactive inspection markup canvas with millimeter crosshair reticle, live drag preview for circle highlights and directional arrows with computed arrowheads, tap-to-place scale callouts, and full undo/redo history. Flattens vector annotations onto 2048 px capped 82% JPEG captures and computes streaming 8 KB Okio SHA-256 digests before queuing upload.

### 5. HTTP 409 Optimistic Locking & Three-Way Conflict Merge Matrix
![HTTP 409 Three-Way Conflict Merge](docs/images/05_conflict_three_way_merge.jpg)

Server-enforced `(structure_id, version)` uniqueness under `RepeatableRead` isolation prevents silent Last-Write-Wins overwrites when two engineers inspect the same structure offline. On `HTTP 409 Conflict`, the client persists the authoritative server snapshot and opens a field-by-field diff matrix with additive union merging of defect pins by default, recomputing the SHA-256 seal at `serverVersion + 1`.

### 6. Desktop Blueprint Defect Heatmap & Chronological Scrubber
![Desktop Blueprint Defect Heatmap](docs/images/06_desktop_blueprint_heatmap.jpg)

High-density supervisor heatmap rendering multi-revision defect density across unscaled blueprint geometry with a chronological timeline scrubber. Allows chief engineers to trace structural crack progression and efflorescence evolution block-by-block across inspection versions.

### 7. System Boot Integrity Probe & Role-Based Authentication
![Boot Integrity Probe and Role-Based Auth](docs/images/07_boot_integrity_and_auth.svg)

Cold-start verification screen executing SQLite `PRAGMA quick_check`, `PRAGMA foreign_key_check`, and Android Keystore / Desktop AES-GCM credential vault probes before routing. Supports HS256 JWT authentication with token-family reuse detection as well as zero-setup offline sandbox sessions for Inspector and Supervisor roles.

### 8. Polymorphic Schema-Driven Checklist & Cryptographic Ledger Sealer
![Polymorphic Checklist and SHA-256 Sealer](docs/images/08_polymorphic_checklist_sealer.svg)

Dynamically renders structure-specific engineering checklists from `@Serializable` polymorphic schemas (`SliderField`, `SegmentedGradeField`, `HazardToggleField` with mandatory conditional justification, and `TextNoteField`). Validates all constraints via `InspectionValidator` and computes a canonical length-prefixed SHA-256 block hash linked to the structure's previous record tip.

### 9. Cryptographic Audit Chain Console & Compliance Certificate
![Cryptographic Audit Chain Console](docs/images/09_cryptographic_audit_console.svg)

Genesis-to-tip chain verifier running sequential `LedgerHasher.verifyChain()` audits across every committed block for a structure. Flags hash breaks or `previousRecordHash` tampering per block and generates a deterministic Markdown compliance audit certificate ready for regulatory archival.

### 10. Dynamic Schema Builder & Resumable Media-First Sync Pipeline
![Dynamic Schema Builder and Media-First Sync Pipeline](docs/images/10_schema_builder_and_sync_pipeline.svg)

Supervisor asset provisioning workspace with live mobile checklist preview that publishes new infrastructure elements (such as `DM-03` Kaptai Spillway) and JSON checklist schemas directly to Ktor and SQLDelight. Paired with `SyncEngine`, a single-`Mutex` outbox processor enforcing media-first resumable photo verification (`X-Content-SHA256`) and capped exponential backoff (`2s..300s`, 50%-100% jitter).

---

## System Architecture

```mermaid
flowchart LR
    subgraph Android["Android Field Terminal (:strata-android-app)"]
        Sensor["AndroidStructuralSensorManager\n(TYPE_ACCELEROMETER + Emulator Fallback)"]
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
        Hasher["LedgerHasher\n(Canonical SHA-256 + 8KB Stream Hash)"]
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
    alt Version and previousRecordHash match authoritative tip
        API-->>Sync: 200 OK (committed block)
        Sync->>Field: Mark SYNCED & update structure tip hash
        API-->>WS: Broadcast TelemetryEnvelope
    else Concurrent colleague committed first (version or chain mismatch)
        API-->>Sync: 409 Conflict (ConflictResponse w/ server record)
        Sync->>Field: Persist CONFLICT_DETECTED + serverConflictPayloadJson
        Field->>Field: 3-Way Merge (additive defect pin union) -> re-hash & re-queue
    end
```

---

## Repository Folder & File Map

```text
vanguard-strata/
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
├── gradlew / gradlew.bat
├── Dockerfile
├── docker-compose.yml
├── README.md
├── config/
│   └── detekt/
│       └── detekt.yml                                  # Strict Kotlin static analysis (warningsAsErrors=true)
├── gradle/
│   ├── libs.versions.toml                              # Centralized KMP, Compose, Ktor, SQLDelight, AGP catalog
│   └── wrapper/
│       ├── gradle-wrapper.jar
│       └── gradle-wrapper.properties                   # Gradle 9.3.1 distribution
├── docs/
│   ├── adr/
│   │   ├── 001-sqldelight-transactional-outbox.md
│   │   ├── 002-optimistic-locking-409-three-way-merge.md
│   │   ├── 003-canonical-string-sha256-hash-chaining.md
│   │   └── 004-low-pass-gravity-isolation-60hz-telemetry.md
│   └── images/
│       ├── 01_command_center_ops_board.jpg
│       ├── 02_field_blueprint_workspace.jpg
│       ├── 03_hardware_telemetry_suite.jpg
│       ├── 04_crack_markup_studio.jpg
│       ├── 05_conflict_three_way_merge.jpg
│       ├── 06_desktop_blueprint_heatmap.jpg
│       ├── 07_boot_integrity_and_auth.svg
│       ├── 08_polymorphic_checklist_sealer.svg
│       ├── 09_cryptographic_audit_console.svg
│       └── 10_schema_builder_and_sync_pipeline.svg
├── build-logic/                                        # Custom Kotlin DSL Gradle Convention Plugins
│   ├── build.gradle.kts
│   ├── settings.gradle.kts
│   └── src/main/kotlin/
│       ├── strata.compose.feature.gradle.kts
│       ├── strata.detekt.gradle.kts
│       ├── strata.kmp.library.gradle.kts
│       └── strata.ktor.server.gradle.kts
├── strata-contracts/                                   # Pure KMP Shared Domain & Cryptographic Contracts
│   ├── build.gradle.kts
│   └── src/
│       ├── commonMain/kotlin/io/vanguard/strata/contracts/
│       │   ├── ApiRoutes.kt
│       │   ├── InspectionModels.kt
│       │   ├── InspectionValidator.kt
│       │   ├── LedgerHasher.kt
│       │   ├── StrataClock.kt
│       │   ├── StrataResult.kt
│       │   └── StrataValueTypes.kt
│       └── commonTest/kotlin/io/vanguard/strata/contracts/
│           ├── InspectionValidatorTest.kt
│           └── LedgerHasherTest.kt
├── strata-engine-server/                               # Pure Kotlin Ktor Netty Backend + Exposed DSL
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── kotlin/io/vanguard/strata/server/
│       │   │   ├── Application.kt
│       │   │   ├── config/ServerConfig.kt
│       │   │   ├── db/
│       │   │   │   ├── DataSeeder.kt
│       │   │   │   ├── DatabaseFactory.kt
│       │   │   │   ├── SchemaMigrationRunner.kt
│       │   │   │   ├── StrataRepositories.kt
│       │   │   │   └── Tables.kt
│       │   │   ├── media/MediaStorageService.kt
│       │   │   ├── routes/
│       │   │   │   ├── StrataRoutes.kt
│       │   │   │   └── TelemetryHub.kt
│       │   │   └── security/
│       │   │       ├── AuthService.kt
│       │   │       └── PureKotlinPasswordHasher.kt
│       │   └── resources/logback.xml
│       └── test/kotlin/io/vanguard/strata/server/
│           └── StrataServerIntegrationTest.kt
├── strata-terminal-client/                             # Compose Multiplatform Shared Client Modules
│   ├── build.gradle.kts
│   ├── core-model/
│   │   ├── build.gradle.kts
│   │   └── src/commonMain/kotlin/io/vanguard/strata/client/model/
│   │       └── ClientModels.kt
│   ├── core-database/
│   │   ├── build.gradle.kts
│   │   └── src/
│   │       ├── commonMain/
│   │       │   ├── sqldelight/io/vanguard/strata/db/StrataLedger.sq
│   │       │   └── kotlin/io/vanguard/strata/client/database/
│   │       │       ├── LocalLedgerMappers.kt
│   │       │       ├── LocalLedgerRepository.kt
│   │       │       └── StrataDriverFactory.kt
│   │       ├── androidMain/kotlin/io/vanguard/strata/client/database/
│   │       │   └── StrataDriverFactory.android.kt
│   │       ├── jvmMain/kotlin/io/vanguard/strata/client/database/
│   │       │   └── StrataDriverFactory.jvm.kt
│   │       └── jvmTest/kotlin/io/vanguard/strata/client/database/
│   │           └── LocalLedgerRepositoryTest.kt
│   ├── core-network/
│   │   ├── build.gradle.kts
│   │   └── src/
│   │       ├── commonMain/kotlin/io/vanguard/strata/client/network/
│   │       │   ├── InMemoryCredentialStore.kt
│   │       │   ├── KtorStrataRemoteApi.kt
│   │       │   ├── PlatformNetworkSupport.kt
│   │       │   └── SingleFlightTokenRefresher.kt
│   │       ├── androidMain/kotlin/io/vanguard/strata/client/network/
│   │       │   ├── AndroidKeystoreCredentialStore.kt
│   │       │   └── PlatformNetworkSupport.android.kt
│   │       ├── jvmMain/kotlin/io/vanguard/strata/client/network/
│   │       │   ├── DesktopEncryptedCredentialStore.kt
│   │       │   └── PlatformNetworkSupport.jvm.kt
│   │       └── commonTest/kotlin/io/vanguard/strata/client/network/
│   │           └── SingleFlightTokenRefresherTest.kt
│   ├── core-sync/
│   │   ├── build.gradle.kts
│   │   └── src/
│   │       ├── commonMain/kotlin/io/vanguard/strata/client/sync/
│   │       │   ├── BackoffCalculator.kt
│   │       │   └── SyncEngine.kt
│   │       ├── commonTest/kotlin/io/vanguard/strata/client/sync/
│   │       │   └── BackoffCalculatorTest.kt
│   │       └── jvmTest/kotlin/io/vanguard/strata/client/sync/
│   │           └── SyncEngineTest.kt
│   ├── core-telemetry/
│   │   ├── build.gradle.kts
│   │   └── src/
│   │       ├── commonMain/kotlin/io/vanguard/strata/client/telemetry/
│   │       │   ├── StructuralSignalProcessor.kt
│   │       │   ├── SyntheticTelemetrySource.kt
│   │       │   └── TelemetryContracts.kt
│   │       ├── jvmMain/kotlin/io/vanguard/strata/client/telemetry/
│   │       │   └── JvmMediaCaptureBridge.kt
│   │       └── commonTest/kotlin/io/vanguard/strata/client/telemetry/
│   │           └── StructuralSignalProcessorTest.kt
│   ├── core-designsystem/
│   │   ├── build.gradle.kts
│   │   └── src/commonMain/kotlin/io/vanguard/strata/client/designsystem/
│   │       ├── StrataCanvas.kt
│   │       ├── StrataComponents.kt
│   │       └── StrataTheme.kt
│   └── composeApp/
│       ├── build.gradle.kts
│       └── src/
│           ├── commonMain/kotlin/io/vanguard/strata/
│           │   ├── app/
│           │   │   ├── ClientKoinModule.kt
│           │   │   └── StrataNavigationShell.kt
│           │   ├── commandcenter/
│           │   │   ├── CommandCenterViewModel.kt
│           │   │   └── CommandCenterViews.kt
│           │   └── field/
│           │       ├── BlueprintWorkspaceScreen.kt
│           │       ├── BootAndAuthScreens.kt
│           │       ├── ChecklistSealerScreen.kt
│           │       ├── CrackMarkupStudioScreen.kt
│           │       ├── DiagnosticsSuiteScreen.kt
│           │       ├── OfflineDemoSeed.kt
│           │       ├── OutboxConflictScreen.kt
│           │       └── StructureHubScreen.kt
│           ├── desktopMain/kotlin/io/vanguard/strata/desktop/
│           │   └── Main.kt
│           └── desktopTest/kotlin/io/vanguard/strata/field/
│               └── FieldTerminalViewModelTest.kt
└── strata-android-app/                                 # Android Application Host
    ├── build.gradle.kts
    └── src/main/
        ├── AndroidManifest.xml
        ├── res/
        └── kotlin/io/vanguard/strata/android/
            ├── AndroidCameraMediaBridge.kt
            ├── AndroidStructuralSensorManager.kt
            ├── MainActivity.kt
            ├── OutboxSyncWorker.kt
            └── StrataApplication.kt
```

---

## Module Responsibilities

| Module | Responsibility |
| :--- | :--- |
| `build-logic/` | Custom Gradle Kotlin DSL convention plugins (`strata.kmp.library`, `strata.compose.feature`, `strata.ktor.server`, `strata.detekt`) |
| `:strata-contracts` | Shared `@Serializable` DTOs, polymorphic checklist schemas, `@JvmInline value class` types, `LedgerHasher`, `InspectionValidator`, `StrataClock` |
| `:strata-engine-server` | Ktor Netty API server, pure-Kotlin HS256 JWT + token-family reuse revocation, Okio PBKDF2 hashing, Exposed DSL + HikariCP, pure-Kotlin `SchemaMigrationRunner`, 8 KB streaming media vault (`POST /api/v1/media/upload` + `GET /api/v1/media/{filename}`), `/ws/v1/command-stream`, `/health/live`, `/health/ready` |
| `:strata-terminal-client:core-model` | Client domain models (`CachedStructure`, `DraftInspectionPayload`, `LocalInspection`, `CredentialStore`, `SyncBannerStatus`) |
| `:strata-terminal-client:core-database` | SQLDelight schema (`StrataLedger.sq`), SQLite 3.18+ safe `INSERT OR IGNORE` + `UPDATE` queries, `PRAGMA quick_check` / `foreign_key_check`, `LocalLedgerRepository` |
| `:strata-terminal-client:core-network` | Platform credential vaults (`AndroidKeystoreCredentialStore`, `DesktopEncryptedCredentialStore`), single-flight 401 token refresher (`Mutex`), streaming file upload & filtered WebSocket reconnect loop |
| `:strata-terminal-client:core-sync` | `SyncEngine` serialized outbox drainage, resumable media-first upload ordering, capped exponential backoff (`2s..300s`, 50%-100% jitter) |
| `:strata-terminal-client:core-telemetry` | Low-pass gravity filter (`alpha = 0.85`), Exynos `timestampNanos <= 0` wake-up guard, `120`-sample primitive circular ring buffer, tare calibration, JVM vector-flattened media bridge |
| `:strata-terminal-client:core-designsystem` | Monochrome black, charcoal-grey, and white design system (`#09090B`, `#121215`, `#27272A`, `#FAFAFA`) with semantic status badges, tabular monospace numerals, hoisted-`Path` oscilloscope, and `0.5x-8.0x` `BlueprintPinCanvas` |
| `:strata-terminal-client:composeApp` | Shared 8-screen Android/Field UI + 4-view Desktop Command Center (`LiveOperationsBoard`, `BlueprintHeatmapView`, `LedgerAuditConsole`, `StructureSchemaBuilderView`) |
| `:strata-android-app` | Thin Android application host binding `AndroidStructuralSensorManager`, CameraX `AndroidCameraMediaBridge`, WorkManager `OutboxSyncWorker`, and `Lifecycle.State.STARTED` sensor collection |

---

## Quick Start

### Prerequisites
- **JDK 21** (Temurin or Android Studio JBR)
- **Gradle 9.3.1** (configured via wrapper) & **AGP 9.1.1**
- **Android SDK Platform 36** (`strata.android.compileSdk=36` in `gradle.properties`)
- **Docker** (optional, for running Ktor server + PostgreSQL 16 via Docker Compose)

### 1. Start the Ktor Backend Server

Without PostgreSQL configured, the server boots directly on an embedded PostgreSQL-compatibility H2 database (`./strata-local-db`), executes pure-Kotlin SQL migrations (`V1` and `V2`), and seeds realistic civil infrastructure assets (`BR-204`, `TN-09`, `BR-118`):

```bash
./gradlew :strata-engine-server:run
```

To run Ktor + PostgreSQL 16 together via Docker Compose:

```bash
docker compose up --build
```

### 2. Launch the Desktop Command Center & Field Terminal

```bash
./gradlew :strata-terminal-client:run
```

- Connects to `http://localhost:8080` by default (override with `STRATA_SERVER_URL`).
- **Command Center keyboard shortcuts:** press `1` (Live Operations), `2` (Blueprint Heatmap), `3` (Audit Console), `4` (Schema Builder). Shortcuts automatically pause while editing fields inside Schema Builder.
- **Seeded credentials:**
  - Field Inspector: `inspector@vanguard-strata.io` / `StrataField#2026`
  - Chief Supervisor: `supervisor@vanguard-strata.io` / `StrataCommand#2026`
- **Offline Demo Mode:** choose **Inspector Demo** or **Supervisor Command Center** on the sign-in screen to populate local SQLDelight seed assets and inspect the entire platform without a running backend.

### 3. Build the Android Field Terminal APK

```bash
./gradlew :strata-android-app:assembleDebug
```

Android Emulator connects to `http://10.0.2.2:8080` by default (`android:usesCleartextTraffic="true"` enabled for local development) or runs completely offline in demo mode.

### 4. Run Tests & Static Analysis

```bash
./gradlew check :strata-android-app:assembleDebug --no-daemon
```

---

## Architecture Decision Records

- [ADR-001: SQLDelight Transactional Outbox with Explicit Upserts](docs/adr/001-sqldelight-transactional-outbox.md)
- [ADR-002: Optimistic Concurrency Control (HTTP 409) and 3-Way Field Merge](docs/adr/002-optimistic-locking-409-three-way-merge.md)
- [ADR-003: Canonical Length-Prefixed SHA-256 Ledger Chaining](docs/adr/003-canonical-string-sha256-hash-chaining.md)
- [ADR-004: Low-Pass Gravity Isolation and Lifecycle-Gated 60Hz Telemetry](docs/adr/004-low-pass-gravity-isolation-60hz-telemetry.md)

---

## Engineering Trade-offs & Future Work

- **Custom HS256 JWT + Pure Kotlin Migration Runner vs. Managed Identity/Flyway:** Implementing HS256 signing, token-family refresh reuse revocation, Okio PBKDF2 hashing, and atomic JDBC schema migrations directly in Kotlin keeps the dependency graph minimal and auditable. Supporting multi-tenant enterprise OIDC later would add an external JWKS verifier in `AuthService`.
- **Single-Stream `Mutex` Outbox vs. Parallel File Sharding:** `SyncEngine` serializes outbox drainage behind a single `Mutex` and uploads queued photos per inspection before committing the ledger JSON record, guaranteeing strict `previousRecordHash` ordering per structure.
- **Zero-Crossing Vibration Estimator vs. Full FFT Spectrum:** `StructuralSignalProcessor` tracks dominant-axis zero-crossings inside a 120-sample primitive circular buffer with `alpha = 0.85` gravity removal to stay bounded in allocation at `SENSOR_DELAY_GAME`. Multi-harmonic stay-cable modal analysis can extend this stage with a radix-2 FFT window.
- **Byte-Range Resumable Media Extension:** `SyncEngine` tracks `MediaUploadStatus` per photo pin in SQLDelight so interrupted inspection batches resume cleanly on remaining unuploaded photos backed by 8 KB streaming SHA-256 verification.
