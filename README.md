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
![Boot Integrity Probe and Role-Based Auth](docs/images/07_boot_integrity_and_auth.jpg)

Cold-start verification screen executing SQLite `PRAGMA quick_check`, `PRAGMA foreign_key_check`, and Android Keystore / Desktop AES-GCM credential vault probes before routing. Supports HS256 JWT authentication with token-family reuse detection as well as zero-setup offline sandbox sessions for Inspector and Supervisor roles.

### 8. Polymorphic Schema-Driven Checklist & Cryptographic Ledger Sealer
![Polymorphic Checklist and SHA-256 Sealer](docs/images/08_polymorphic_checklist_sealer.jpg)

Dynamically renders structure-specific engineering checklists from `@Serializable` polymorphic schemas (`SliderField`, `SegmentedGradeField`, `HazardToggleField` with mandatory conditional justification, and `TextNoteField`). Validates all constraints via `InspectionValidator` and computes a canonical length-prefixed SHA-256 block hash linked to the structure's previous record tip.

### 9. Cryptographic Audit Chain Console & Compliance Certificate
![Cryptographic Audit Chain Console](docs/images/09_cryptographic_audit_console.jpg)

Genesis-to-tip chain verifier running sequential `LedgerHasher.verifyChain()` audits across every committed block for a structure. Flags hash breaks or `previousRecordHash` tampering per block and generates a deterministic Markdown compliance audit certificate ready for regulatory archival.

### 10. Dynamic Schema Builder & Resumable Media-First Sync Pipeline
![Dynamic Schema Builder and Media-First Sync Pipeline](docs/images/10_schema_builder_and_sync_pipeline.jpg)

Supervisor asset provisioning workspace with live mobile checklist preview that publishes new infrastructure elements (such as `DM-03` Kaptai Spillway) and JSON checklist schemas directly to Ktor and SQLDelight. Paired with `SyncEngine`, a single-`Mutex` outbox processor enforcing media-first resumable photo verification (`X-Content-SHA256`) and capped exponential backoff (`2s..300s`, 50%-100% jitter).

---

## System Architecture

```mermaid
flowchart LR
    subgraph Android["Android Field Terminal (:app)"]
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

Every folder and Kotlin source file is organized by strict layer ownership so shared contracts, backend services, offline storage, hardware sensors, and UI screens remain cleanly decoupled.

```text
vanguard-strata/
├── build.gradle.kts                                    # Root plugin declarations (apply false)
├── settings.gradle.kts                                 # Multi-module Gradle graph & build-logic includeBuild
├── gradle.properties                                   # JVM heap (-Xmx2048m), Android SDK 36, parallel flags
├── gradlew / gradlew.bat                               # Gradle 9.3.1 wrapper launchers
├── Dockerfile                                          # Multi-stage JDK 21 builder + JRE 21 Alpine Ktor runtime
├── docker-compose.yml                                  # PostgreSQL 16 + Ktor server stack with health checks
├── LICENSE                                             # MIT License
├── README.md                                           # Architecture, 10 feature views, folder map, quick start
├── .github/workflows/ci.yml                            # CI pipeline running Detekt, tests, APK, Desktop, Server dist
├── config/
│   └── detekt/
│       └── detekt.yml                                  # Static analysis rules (warningsAsErrors=true)
├── gradle/
│   ├── libs.versions.toml                              # Single source of truth for KMP, Compose, Ktor, AGP versions
│   └── wrapper/
│       ├── gradle-wrapper.jar
│       └── gradle-wrapper.properties                   # Pinned Gradle 9.3.1 distribution URL
├── docs/
│   ├── adr/                                            # Architecture Decision Records (001-004)
│   │   ├── 001-sqldelight-transactional-outbox.md
│   │   ├── 002-optimistic-locking-409-three-way-merge.md
│   │   ├── 003-canonical-string-sha256-hash-chaining.md
│   │   └── 004-low-pass-gravity-isolation-60hz-telemetry.md
│   └── images/                                         # 10 feature showcase visuals embedded in README.md
│       ├── 01_command_center_ops_board.jpg
│       ├── 02_field_blueprint_workspace.jpg
│       ├── 03_hardware_telemetry_suite.jpg
│       ├── 04_crack_markup_studio.jpg
│       ├── 05_conflict_three_way_merge.jpg
│       ├── 06_desktop_blueprint_heatmap.jpg
│       ├── 07_boot_integrity_and_auth.jpg
│       ├── 08_polymorphic_checklist_sealer.jpg
│       ├── 09_cryptographic_audit_console.jpg
│       └── 10_schema_builder_and_sync_pipeline.jpg
├── build-logic/                                        # Custom Kotlin DSL Gradle Convention Plugins
│   ├── build.gradle.kts                                # Convention plugin classpath dependencies
│   ├── settings.gradle.kts                             # Imports root version catalog into build-logic
│   └── src/main/kotlin/
│       ├── strata.compose.feature.gradle.kts           # Shared Compose Multiplatform (Android + Desktop) setup
│       ├── strata.detekt.gradle.kts                    # Shared Detekt configuration applied across modules
│       ├── strata.kmp.library.gradle.kts               # Pure KMP library targets (JVM + Android)
│       └── strata.ktor.server.gradle.kts               # JVM Ktor backend plugin & packaging setup
├── strata-contracts/                                   # Layer 1: Pure KMP Shared Domain & Protocol Contracts
│   ├── build.gradle.kts
│   └── src/
│       ├── commonMain/kotlin/io/vanguard/strata/contracts/
│       │   ├── ApiRoutes.kt                            # Centralized HTTP/WS paths, query keys, and header names
│       │   ├── InspectionModels.kt                     # @Serializable DTOs, polymorphic checklist fields & answers
│       │   ├── InspectionValidator.kt                  # Shared schema & coordinate validation (client + server)
│       │   ├── LedgerHasher.kt                         # Canonical SHA-256 record hashing, chain audit, 8 KB hashing
│       │   ├── StrataClock.kt                          # Deterministic injectable clock interface
│       │   ├── StrataResult.kt                         # Typed StrataResult<D, E> and sealed StrataError hierarchy
│       │   └── StrataValueTypes.kt                     # @JvmInline value classes (StructureId, Sha256Hex, Millimeters)
│       └── commonTest/kotlin/io/vanguard/strata/contracts/
│           ├── InspectionValidatorTest.kt              # Schema & conditional hazard validation unit tests
│           └── LedgerHasherTest.kt                     # Deterministic hash-chaining & tamper detection tests
├── strata-engine-server/                               # Layer 2: Ktor Netty Backend + Exposed DSL + PostgreSQL/H2
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── kotlin/io/vanguard/strata/server/
│       │   │   ├── Application.kt                      # Ktor engine bootstrap, plugins, JWT auth, dependency wiring
│       │   │   ├── config/ServerConfig.kt              # Env-driven port, DB URL, JWT secret, media dir (H2 fallback)
│       │   │   ├── db/
│       │   │   │   ├── Tables.kt                       # 6 Exposed DSL tables (users, tokens, structures, records, pins, audit)
│       │   │   │   ├── SchemaMigrationRunner.kt        # Pure-Kotlin versioned SQL migration runner (V1, V2)
│       │   │   │   ├── DatabaseFactory.kt              # HikariCP pool init, migration trigger, readiness probe
│       │   │   │   ├── DataSeeder.kt                   # Seeds inspector/supervisor users & BR-204, TN-09, BR-118
│       │   │   │   └── StrataRepositories.kt           # RepeatableRead ledger commit, HTTP 409 lock, chain queries
│       │   │   ├── media/MediaStorageService.kt        # 8 KB streaming media ingestion, SHA-256 verify, retrieval
│       │   │   ├── routes/
│       │   │   │   ├── StrataRoutes.kt                 # Auth, structures, media upload/download, ledger sync, WS
│       │   │   │   ├── StrataWebConsole.kt             # Pure-Kotlin monochrome web command console served at GET /
│       │   │   │   └── TelemetryHub.kt                 # SharedFlow event fan-out for /ws/v1/command-stream
│       │   │   └── security/
│       │   │       ├── AuthService.kt                  # HS256 JWT mint/verify + refresh token family rotation
│       │   │       └── PureKotlinPasswordHasher.kt     # Constant-time PBKDF2-HMAC-SHA256 password hashing
│       │   └── resources/logback.xml                   # Structured JSON logging configuration
│       └── test/kotlin/io/vanguard/strata/server/
│           └── StrataServerIntegrationTest.kt          # Full Ktor testApplication HTTP, 409, tamper, RBAC, health tests
├── strata-terminal-client/                             # Layer 3: Shared Compose Multiplatform Client Modules
│   ├── build.gradle.kts                                # Convenience :strata-terminal-client:run task alias
│   ├── core-model/                                     # Client-only models & platform interfaces (zero UI/DB deps)
│   │   ├── build.gradle.kts
│   │   └── src/commonMain/kotlin/io/vanguard/strata/client/model/
│   │       └── ClientModels.kt                         # CachedStructure, DraftInspectionPayload, CredentialStore
│   ├── core-database/                                  # SQLDelight Single Source of Truth (SSOT) & Outbox
│   │   ├── build.gradle.kts
│   │   └── src/
│   │       ├── commonMain/
│   │       │   ├── sqldelight/io/vanguard/strata/db/StrataLedger.sq   # Tables & explicit upsert/outbox SQL queries
│   │       │   └── kotlin/io/vanguard/strata/client/database/
│   │       │       ├── LocalLedgerMappers.kt           # Maps SQLDelight entities to domain models
│   │       │       ├── LocalLedgerRepository.kt        # Atomic draft autosave, SHA-256 seal, outbox & 409 merge
│   │       │       └── StrataDriverFactory.kt          # Expect driver factory + PRAGMA integrity check contract
│   │       ├── androidMain/.../StrataDriverFactory.android.kt         # AndroidSqliteDriver + foreign_key_check
│   │       ├── jvmMain/.../StrataDriverFactory.jvm.kt                 # JdbcSqliteDriver for Desktop & JVM tests
│   │       └── jvmTest/.../LocalLedgerRepositoryTest.kt               # Transactional outbox & conflict state tests
│   ├── core-network/                                   # Ktor HTTP/WS Client & Encrypted Credential Vaults
│   │   ├── build.gradle.kts
│   │   └── src/
│   │       ├── commonMain/kotlin/io/vanguard/strata/client/network/
│   │       │   ├── KtorStrataRemoteApi.kt              # Typed REST client, multipart uploader, filtered WS stream
│   │       │   ├── SingleFlightTokenRefresher.kt       # Mutex-guarded single-flight 401 token refresh
│   │       │   ├── InMemoryCredentialStore.kt          # Ephemeral store for unit/integration tests
│   │       │   └── PlatformNetworkSupport.kt           # Expect HTTP engine & Okio file streamer factories
│   │       ├── androidMain/.../AndroidKeystoreCredentialStore.kt      # AES-256-GCM hardware-backed Keystore vault
│   │       ├── androidMain/.../PlatformNetworkSupport.android.kt      # OkHttp engine & Android file streamer
│   │       ├── jvmMain/.../DesktopEncryptedCredentialStore.kt         # AES-GCM encrypted local file vault for Desktop
│   │       ├── jvmMain/.../PlatformNetworkSupport.jvm.kt              # CIO engine & JVM file streamer
│   │       └── commonTest/.../SingleFlightTokenRefresherTest.kt       # Concurrent 401 refresh deduplication tests
│   ├── core-sync/                                      # Offline Sync Engine & Backoff Scheduler
│   │   ├── build.gradle.kts
│   │   └── src/
│   │       ├── commonMain/kotlin/io/vanguard/strata/client/sync/
│   │       │   ├── SyncEngine.kt                       # Mutex-serialized media-first outbox flush & 409 handler
│   │       │   └── BackoffCalculator.kt                # Capped exponential backoff (2s..300s) with 50%-100% jitter
│   │       ├── commonTest/.../BackoffCalculatorTest.kt # Backoff bounds & jitter distribution tests
│   │       └── jvmTest/.../SyncEngineTest.kt           # Resumable media skip, 409 conflict, and retry tests
│   ├── core-telemetry/                                 # Hardware Sensor DSP & Media Flattening Contracts
│   │   ├── build.gradle.kts
│   │   └── src/
│   │       ├── commonMain/kotlin/io/vanguard/strata/client/telemetry/
│   │       │   ├── TelemetryContracts.kt               # StructuralTelemetrySource, MediaCaptureBridge, frames
│   │       │   ├── StructuralSignalProcessor.kt        # alpha=0.85 gravity filter, tare offset, 120-sample ring
│   │       │   └── SyntheticTelemetrySource.kt         # Realistic 60 Hz synthetic waveform (Desktop & emulator)
│   │       ├── jvmMain/.../JvmMediaCaptureBridge.kt    # Desktop AWT vector flattening + streaming SHA-256
│   │       └── commonTest/.../StructuralSignalProcessorTest.kt        # Gravity filter, tare & frequency DSP tests
│   ├── core-designsystem/                              # White, Black & Grey UI Theme & Zero-Allocation Canvases
│   │   ├── build.gradle.kts
│   │   └── src/commonMain/kotlin/io/vanguard/strata/client/designsystem/
│   │       ├── StrataTheme.kt                          # Crisp white, black, and neutral grey palette & tabular mono type
│   │       ├── StrataComponents.kt                     # Hairline white panels, matte black 48dp buttons, monochrome sync bar
│   │       └── StrataCanvas.kt                         # White CAD BlueprintPinCanvas (0.5x-8.0x), inclinometer, oscilloscope
│   └── composeApp/                                     # MVI Screens, ViewModels, DI & Desktop Entry Point
│       ├── build.gradle.kts
│       └── src/
│           ├── commonMain/kotlin/io/vanguard/strata/
│           │   ├── app/
│           │   │   ├── ClientKoinModule.kt             # Shared Koin DI graph wiring DB, Network, Sync, VMs
│           │   │   └── StrataNavigationShell.kt        # Type-safe StrataRoute navigation & safe-area container
│           │   ├── commandcenter/
│           │   │   ├── CommandCenterViewModel.kt       # Desktop/Supervisor MVI state, WS feed, chain audit
│           │   │   └── CommandCenterViews.kt           # Ops Board, Heatmap, Audit Console, Schema Builder views
│           │   └── field/
│           │       ├── BootAndAuthScreens.kt           # Cold-start PRAGMA/Keystore probe & Sign-In / Demo launch
│           │       ├── StructureHubScreen.kt           # Asset search, category filters, sync status & Sign-Out
│           │       ├── BlueprintWorkspaceScreen.kt     # ActiveInspectionCoordinator (300ms autosave) & pin editor
│           │       ├── DiagnosticsSuiteScreen.kt       # Lifecycle-gated inclinometer, oscilloscope & 3s burst
│           │       ├── CrackMarkupStudioScreen.kt      # Vector circle/arrow/callout canvas & photo SHA-256 sealer
│           │       ├── ChecklistSealerScreen.kt        # Polymorphic checklist renderer & SHA-256 ledger sealer
│           │       ├── OutboxConflictScreen.kt         # Outbox monitor, sync logs & HTTP 409 three-way merger
│           │       └── OfflineDemoSeed.kt              # Offline AASHTO/Eurocode fallback seed & 409 simulator
│           ├── desktopMain/kotlin/io/vanguard/strata/desktop/
│           │   └── Main.kt                             # Compose Desktop entry point (Koin + SQLite + Window)
│           └── desktopTest/kotlin/io/vanguard/strata/field/
│               └── FieldTerminalViewModelTest.kt       # End-to-end ViewModel tests (Boot, Auth, Draft, Seal, 409)
└── app/                                                # Layer 4: Thin Android Platform Host APK
    ├── build.gradle.kts                                # Android application config (compileSdk 36, Compose, Koin)
    └── src/main/
        ├── AndroidManifest.xml                         # Permissions, cleartext local dev, MainActivity launcher
        ├── res/                                        # Launcher vector drawable & Android backup rules
        └── kotlin/io/vanguard/strata/android/
            ├── StrataApplication.kt                    # Starts Koin with Android drivers, Keystore, sensors, camera
            ├── MainActivity.kt                         # Hosts VanguardStrataRoot, lifecycle state, network listener
            ├── AndroidStructuralSensorManager.kt       # TYPE_ACCELEROMETER callbackFlow w/ emulator fallback
            ├── AndroidCameraMediaBridge.kt             # CameraX capture, 2048px downsample, vector burn-in, SHA-256
            └── OutboxSyncWorker.kt                     # WorkManager background outbox sync on NetworkType.CONNECTED
```

### How Modules & Files Interconnect

1. **Shared Protocol & Validation (`:strata-contracts`):** Both `:strata-engine-server` and `:strata-terminal-client:*` depend on `:strata-contracts`. `ApiRoutes` defines every REST and WebSocket route once (`AUTH_*`, `STRUCTURES`, `MEDIA_UPLOAD`, `MEDIA_DOWNLOAD_TEMPLATE`, `LEDGER_SYNC`, `LEDGER_CHAIN_TEMPLATE`, `COMMAND_STREAM_WS`), while `LedgerHasher` and `InspectionValidator` run identical cryptographic and schema checks on client and server.
2. **Dependency Injection Wiring (`ClientKoinModule.kt`):** Platform entry points (`StrataApplication.kt` on Android and `desktop/Main.kt` on Desktop) call `strataSharedClientModule(...)`, supplying only platform-specific implementations (`StrataDriverFactory`, `CredentialStore`, `StructuralTelemetrySource`, `MediaCaptureBridge`). All ViewModels, `LocalLedgerRepository`, `KtorStrataRemoteApi`, `SyncEngine`, and `ActiveInspectionCoordinator` are shared across both platforms.
3. **Offline-First SSOT Flow:** UI screens in `composeApp` never read raw network responses directly. `KtorStrataRemoteApi` fetches/pushes via Ktor, `SyncEngine` writes outcomes into `LocalLedgerRepository` (SQLDelight), and ViewModels observe reactive SQLDelight `Flow` streams exclusively.
4. **Session & Route Lifecycle (`StrataNavigationShell.kt`):** `VanguardStrataRoot` boots through `BootIntegrityScreen` (verifying SQLite + Keystore), routes to `AuthScreen` or directly into `StructureHubScreen` / `CommandCenterScreen`, and connects `BlueprintWorkspaceScreen` -> `DiagnosticsSuiteScreen` / `CrackMarkupStudioScreen` / `ChecklistSealerScreen` -> `OutboxConflictScreen`. Signing out revokes the server refresh token (`POST /api/v1/auth/logout`), clears the encrypted vault, and resets `ActiveInspectionCoordinator`.

---

## Module Responsibilities

| Module | Responsibility |
| :--- | :--- |
| `build-logic/` | Custom Gradle Kotlin DSL convention plugins (`strata.kmp.library`, `strata.compose.feature`, `strata.ktor.server`, `strata.detekt`) |
| `:strata-contracts` | Shared `@Serializable` DTOs, polymorphic checklist schemas, `@JvmInline value class` types, `LedgerHasher`, `InspectionValidator`, `StrataClock` |
| `:strata-engine-server` | Ktor Netty API server, Pure-Kotlin web Command Console (`GET /`), HS256 JWT + token-family reuse revocation, Okio PBKDF2 hashing, Exposed DSL + HikariCP, pure-Kotlin `SchemaMigrationRunner`, 8 KB streaming media vault (`POST /api/v1/media/upload` + `GET /api/v1/media/{filename}`), `/ws/v1/command-stream`, `/health/live`, `/health/ready` |
| `:strata-terminal-client:core-model` | Client domain models (`CachedStructure`, `DraftInspectionPayload`, `LocalInspection`, `CredentialStore`, `SyncBannerStatus`) |
| `:strata-terminal-client:core-database` | SQLDelight schema (`StrataLedger.sq`), SQLite 3.18+ safe `INSERT OR IGNORE` + `UPDATE` queries, `PRAGMA quick_check` / `foreign_key_check`, `LocalLedgerRepository` |
| `:strata-terminal-client:core-network` | Platform credential vaults (`AndroidKeystoreCredentialStore`, `DesktopEncryptedCredentialStore`), single-flight 401 token refresher (`Mutex`), streaming file upload & filtered WebSocket reconnect loop |
| `:strata-terminal-client:core-sync` | `SyncEngine` serialized outbox drainage, resumable media-first upload ordering, capped exponential backoff (`2s..300s`, 50%-100% jitter) |
| `:strata-terminal-client:core-telemetry` | Low-pass gravity filter (`alpha = 0.85`), Exynos `timestampNanos <= 0` wake-up guard, `120`-sample primitive circular ring buffer, tare calibration, JVM vector-flattened media bridge |
| `:strata-terminal-client:core-designsystem` | Crisp white, black, and neutral grey architectural design system (`#F5F5F7` canvas, `#FFFFFF` panels, `#D4D4D8` hairline borders, `#0A0A0A` primary ink and actions), tabular monospace numerals, hoisted-`Path` oscilloscope, and `0.5x-8.0x` `BlueprintPinCanvas` |
| `:strata-terminal-client:composeApp` | Shared 8-screen Android/Field UI + 4-view Desktop Command Center (`LiveOperationsBoard`, `BlueprintHeatmapView`, `LedgerAuditConsole`, `StructureSchemaBuilderView`) |
| `:app` | Thin Android application host binding `AndroidStructuralSensorManager`, CameraX `AndroidCameraMediaBridge`, WorkManager `OutboxSyncWorker`, and `Lifecycle.State.STARTED` sensor collection |

---

## Quick Start

### Prerequisites
- **JDK 21** (Temurin or Android Studio JBR)
- **Gradle 9.3.1** (configured via wrapper) & **AGP 9.1.1**
- **Android SDK Platform 36** (`strata.android.compileSdk=36` in `gradle.properties`)
- **Docker** (optional, for running Ktor server + PostgreSQL 16 via Docker Compose)

### 1. Start the Ktor Backend Server & Web Command Console

Without PostgreSQL configured, the server boots directly on an embedded PostgreSQL-compatibility H2 database (`./strata-local-db`), executes pure-Kotlin SQL migrations (`V1` and `V2`), seeds realistic civil infrastructure assets (`BR-204`, `TN-09`, `BR-118`), and serves the monochrome Web Command Console at `GET /` (port priority: `STRATA_PORT` -> `DEFAULT_APP_PORT` -> `PORT` -> `8080`):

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
./gradlew :app:assembleDebug
```

Android Emulator connects to `http://10.0.2.2:8080` by default (`android:usesCleartextTraffic="true"` enabled for local development) or runs completely offline in demo mode.

### 4. Run Tests & Static Analysis

```bash
./gradlew check :app:assembleDebug --no-daemon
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

---

## License

This project is licensed under the [MIT License](LICENSE).
