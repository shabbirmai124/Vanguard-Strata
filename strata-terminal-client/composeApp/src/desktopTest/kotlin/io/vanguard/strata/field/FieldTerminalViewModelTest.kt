package io.vanguard.strata.field

import app.cash.turbine.test
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.core.Input
import io.vanguard.strata.client.database.DatabaseIntegrityReport
import io.vanguard.strata.client.database.LocalLedgerRepository
import io.vanguard.strata.client.database.StrataDriverFactory
import io.vanguard.strata.client.network.InMemoryCredentialStore
import io.vanguard.strata.client.network.KtorStrataRemoteApi
import io.vanguard.strata.client.network.LocalFileStreamer
import io.vanguard.strata.client.sync.SyncEngine
import io.vanguard.strata.commandcenter.CommandCenterIntent
import io.vanguard.strata.commandcenter.CommandCenterTab
import io.vanguard.strata.commandcenter.CommandCenterViewModel
import io.vanguard.strata.contracts.ChecklistAnswer
import io.vanguard.strata.contracts.DefectPin
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.SeverityLevel
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.SyncState
import io.vanguard.strata.contracts.UserRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class FieldTerminalViewModelTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val testDispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createOfflineRemoteApi(store: InMemoryCredentialStore): KtorStrataRemoteApi {
        val mockEngine = MockEngine(
            MockEngineConfig().apply {
                dispatcher = testDispatcher
                addHandler { respond("offline", HttpStatusCode.ServiceUnavailable) }
            }
        )
        val streamer = object : LocalFileStreamer {
            override fun openInput(path: String): Input = kotlinx.io.Buffer()
            override fun fileSize(path: String): Long = 0L
        }
        return KtorStrataRemoteApi("http://localhost:8080", store, streamer, json) { mockEngine }
    }

    @Test
    fun `boot integrity viewmodel detects sqlite corruption without routing forward`() = runTest {
        val store = InMemoryCredentialStore()
        val vm = BootIntegrityViewModel(
            integrityProbe = {
                DatabaseIntegrityReport(integrityOk = false, foreignKeysValid = true, detail = "quick_check=corrupt")
            },
            credentialStore = store,
            scope = CoroutineScope(SupervisorJob() + testDispatcher)
        )
        vm.dispatch(BootIntent.RunChecks)
        assertTrue(vm.state.value.corruptionDetected)
        assertFalse(vm.state.value.databaseOk ?: true)
    }

    @Test
    fun `recruiter demo offline sandbox seeds structures and authenticates cleanly`() = runTest {
        val clock = StrataClock { 1_764_316_800_000L }
        val driver = StrataDriverFactory().createDriver()
        val repo = LocalLedgerRepository(driver, clock, json, ioDispatcher = testDispatcher)
        val store = InMemoryCredentialStore()
        val api = createOfflineRemoteApi(store)
        val syncEngine = SyncEngine(repo, api, clock)
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val vm = AuthViewModel(api, store, repo, syncEngine, clock, scope)

        vm.effects.test {
            vm.dispatch(AuthIntent.LaunchRecruiterDemo(UserRole.INSPECTOR))
            val effect = awaitItem()
            assertEquals(AuthEffect.Authenticated(UserRole.INSPECTOR, offlineSeeded = true), effect)
            cancelAndIgnoreRemainingEvents()
        }

        repo.observeStructures().test {
            val structures = awaitItem()
            assertEquals(3, structures.size)
            assertTrue(structures.any { it.summary.structureCode == "BR-204" })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `command center audit verifier detects valid chain and produces certificate`() = runTest {
        val clock = StrataClock { 1_764_316_800_000L }
        val driver = StrataDriverFactory().createDriver()
        val repo = LocalLedgerRepository(driver, clock, json, ioDispatcher = testDispatcher)
        repo.upsertStructures(OfflineDemoSeed.defaultStructures())

        val blockHash = LedgerHasher.computeHash(
            recordId = "rec-audit-1",
            structureId = "struct-br-204",
            inspectorId = "user-inspector-demo",
            version = 1L,
            clientCapturedAtEpochMillis = 1_764_316_000_000L,
            latitude = 23.467500,
            longitude = 90.261800,
            severity = SeverityLevel.MODERATE,
            checklistAnswers = listOf(ChecklistAnswer.NumericAnswer("spalling_depth_mm", 12.0)),
            pins = listOf(
                DefectPin(
                    pinId = "p1",
                    pinNumber = 1,
                    normalizedX = 0.2f,
                    normalizedY = 0.4f,
                    crackWidthMm = 0.35,
                    tiltAngleDegrees = 0.5,
                    peakVibrationHz = 12.0,
                    photoSha256 = "a".repeat(LedgerHasher.SHA256_HEX_LENGTH),
                    notes = "Flexural hairline crack"
                )
            ),
            previousRecordHash = LedgerHasher.GENESIS_HASH
        )
        val serverRecord = InspectionLedgerRecord(
            recordId = "rec-audit-1",
            structureId = "struct-br-204",
            inspectorId = "user-inspector-demo",
            inspectorName = "Eng. Tariq Rahman",
            version = 1L,
            clientCapturedAtEpochMillis = 1_764_316_000_000L,
            latitude = 23.467500,
            longitude = 90.261800,
            severity = SeverityLevel.MODERATE,
            checklistAnswers = listOf(ChecklistAnswer.NumericAnswer("spalling_depth_mm", 12.0)),
            pins = listOf(
                DefectPin(
                    pinId = "p1",
                    pinNumber = 1,
                    normalizedX = 0.2f,
                    normalizedY = 0.4f,
                    crackWidthMm = 0.35,
                    tiltAngleDegrees = 0.5,
                    peakVibrationHz = 12.0,
                    photoSha256 = "a".repeat(LedgerHasher.SHA256_HEX_LENGTH),
                    notes = "Flexural hairline crack"
                )
            ),
            previousRecordHash = LedgerHasher.GENESIS_HASH,
            recordHash = blockHash
        )

        val mockConfig = MockEngineConfig().apply {
            dispatcher = testDispatcher
            addHandler { request ->
                if (request.url.encodedPath.contains("/chain")) {
                    respond(
                        json.encodeToString(listOf(serverRecord)),
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                    )
                } else {
                    respond("[]", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
                }
            }
        }
        val engine = MockEngine(mockConfig)
        val streamer = object : LocalFileStreamer {
            override fun openInput(path: String): Input = kotlinx.io.Buffer()
            override fun fileSize(path: String): Long = 0L
        }
        val api = KtorStrataRemoteApi("http://localhost:8080", InMemoryCredentialStore(), streamer, json) { engine }
        val syncEngine = SyncEngine(repo, api, clock)
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val vm = CommandCenterViewModel(
            localRepository = repo,
            remoteApi = api,
            syncEngine = syncEngine,
            clock = clock,
            scope = scope,
            defaultDispatcher = testDispatcher
        )

        vm.dispatch(CommandCenterIntent.SelectStructure("struct-br-204"))
        vm.dispatch(CommandCenterIntent.SelectTab(CommandCenterTab.AUDIT_CONSOLE))
        vm.dispatch(CommandCenterIntent.VerifyCompleteChain)

        vm.state.test {
            var current = awaitItem()
            while (current.auditReport == null) {
                current = awaitItem()
            }
            val report = current.auditReport
            assertNotNull(report)
            assertTrue(report.allValid)
            assertEquals(1, report.verifiedBlocks)
            assertTrue(current.exportedCertificate.orEmpty().contains("VERIFIED"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `blueprint workspace debounces pin drops into sqldelight draft before seal`() = runTest {
        val debounceDispatcher = StandardTestDispatcher(testScheduler)
        val clock = StrataClock { 1_764_316_800_000L }
        val driver = StrataDriverFactory().createDriver()
        val repo = LocalLedgerRepository(driver, clock, json, ioDispatcher = debounceDispatcher)
        repo.upsertStructures(OfflineDemoSeed.defaultStructures())
        val store = InMemoryCredentialStore()
        store.saveTokens(OfflineDemoSeed.demoInspectorTokens())

        val scope = CoroutineScope(SupervisorJob() + debounceDispatcher)
        val coordinator = ActiveInspectionCoordinator(repo, store, clock, scope)
        val workspaceVm = BlueprintWorkspaceViewModel(coordinator, repo, scope)

        workspaceVm.dispatch(BlueprintIntent.OpenStructure("struct-br-204"))
        advanceUntilIdle()
        workspaceVm.dispatch(BlueprintIntent.DropPin(normX = 0.42f, normY = 0.61f))

        advanceTimeBy(400L)
        advanceUntilIdle()

        val persisted = (repo.loadLatestDraft("struct-br-204") as StrataResult.Success).data
        assertNotNull(persisted)
        assertEquals(SyncState.DRAFT, persisted.syncState)
        assertEquals(1, persisted.localPins.size)
        assertEquals(0.42f, persisted.localPins.first().pin.normalizedX)
    }

    @Test
    fun `checklist sealer validates schema rules and seals valid record into outbox`() = runTest {
        val clock = StrataClock { 1_764_316_800_000L }
        val driver = StrataDriverFactory().createDriver()
        val repo = LocalLedgerRepository(driver, clock, json, ioDispatcher = testDispatcher)
        repo.upsertStructures(OfflineDemoSeed.defaultStructures())
        val store = InMemoryCredentialStore()
        store.saveTokens(OfflineDemoSeed.demoInspectorTokens())
        val api = createOfflineRemoteApi(store)
        val syncEngine = SyncEngine(repo, api, clock)

        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val coordinator = ActiveInspectionCoordinator(repo, store, clock, scope)
        coordinator.openStructureInspection("struct-br-204")
        coordinator.dropPin(0.35f, 0.55f)

        val sealerVm = ChecklistSealerViewModel(coordinator, syncEngine, scope)
        sealerVm.dispatch(ChecklistIntent.SealAndCommit)
        assertNotNull(sealerVm.state.value.validationError)

        sealerVm.dispatch(
            ChecklistIntent.AnswerChanged(ChecklistAnswer.NumericAnswer("spalling_depth_mm", 14.5))
        )
        sealerVm.dispatch(
            ChecklistIntent.AnswerChanged(ChecklistAnswer.OptionAnswer("corrosion_grade", "CS3-Poor"))
        )
        sealerVm.dispatch(
            ChecklistIntent.AnswerChanged(
                ChecklistAnswer.BooleanAnswer("evacuation_hazard", flagged = true, conditionalComment = "")
            )
        )
        sealerVm.dispatch(ChecklistIntent.SealAndCommit)
        assertNotNull(sealerVm.state.value.validationError)

        sealerVm.dispatch(
            ChecklistIntent.AnswerChanged(
                ChecklistAnswer.BooleanAnswer(
                    questionId = "evacuation_hazard",
                    flagged = true,
                    conditionalComment = "Lane 2 shoulder shoring required prior to live freight"
                )
            )
        )
        sealerVm.dispatch(ChecklistIntent.SeverityChanged(SeverityLevel.CRITICAL_HAZARD))
        sealerVm.dispatch(ChecklistIntent.SealAndCommit)

        val sealed = sealerVm.state.value.sealedRecord
        assertNotNull(sealed)
        assertEquals(LedgerHasher.SHA256_HEX_LENGTH, sealed.recordHash.length)
        assertEquals(1, sealed.pins.size)
        repo.observeOutboxRecords().test {
            val outbox = awaitItem()
            assertEquals(1, outbox.size)
            assertEquals(sealed.recordId, outbox.first().record.recordId)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `outbox conflict resolver merges local and colleague pins additively on http 409`() = runTest {
        val clock = StrataClock { 1_764_316_800_000L }
        val driver = StrataDriverFactory().createDriver()
        val repo = LocalLedgerRepository(driver, clock, json, ioDispatcher = testDispatcher)
        repo.upsertStructures(OfflineDemoSeed.defaultStructures())
        val store = InMemoryCredentialStore()
        store.saveTokens(OfflineDemoSeed.demoInspectorTokens())
        val api = createOfflineRemoteApi(store)
        val syncEngine = SyncEngine(repo, api, clock)

        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val coordinator = ActiveInspectionCoordinator(repo, store, clock, scope)
        coordinator.openStructureInspection("struct-br-204")
        coordinator.dropPin(0.25f, 0.45f)
        coordinator.updateChecklistAnswer(ChecklistAnswer.NumericAnswer("spalling_depth_mm", 18.0))
        coordinator.updateChecklistAnswer(ChecklistAnswer.OptionAnswer("corrosion_grade", "CS2-Fair"))
        coordinator.updateChecklistAnswer(ChecklistAnswer.BooleanAnswer("evacuation_hazard", false, ""))
        val sealed = (coordinator.sealDraft() as StrataResult.Success).data

        val outboxVm = OutboxConflictViewModel(repo, syncEngine, scope)
        outboxVm.dispatch(OutboxIntent.SimulateDemoConflict(sealed.recordId))
        val activeMerge = outboxVm.state.value.activeMerge
        assertNotNull(activeMerge)
        assertEquals(2, activeMerge.includedPinIds.size)

        outboxVm.dispatch(OutboxIntent.ToggleSeverityChoice(useServer = true))
        outboxVm.dispatch(OutboxIntent.ConfirmThreeWayMerge)

        repo.observeOutboxRecords().test {
            val items = awaitItem()
            val merged = items.first { it.record.recordId == sealed.recordId }
            assertEquals(SyncState.QUEUED_FOR_SYNC, merged.syncState)
            assertEquals(SeverityLevel.CRITICAL_HAZARD, merged.record.severity)
            assertEquals(2, merged.record.pins.size)
            assertEquals(activeMerge.serverRecord.version + 1L, merged.record.version)
            assertEquals(activeMerge.serverRecord.recordHash, merged.record.previousRecordHash)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `schema builder provisions new asset offline into sqldelight when server is unreachable`() = runTest {
        val clock = StrataClock { 1_764_316_900_000L }
        val driver = StrataDriverFactory().createDriver()
        val repo = LocalLedgerRepository(driver, clock, json, ioDispatcher = testDispatcher)
        repo.upsertStructures(OfflineDemoSeed.defaultStructures())
        val store = InMemoryCredentialStore()
        val api = createOfflineRemoteApi(store)
        val syncEngine = SyncEngine(repo, api, clock)
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val vm = CommandCenterViewModel(
            localRepository = repo,
            remoteApi = api,
            syncEngine = syncEngine,
            clock = clock,
            scope = scope,
            defaultDispatcher = testDispatcher
        )

        vm.dispatch(CommandCenterIntent.SelectTab(CommandCenterTab.SCHEMA_BUILDER))
        vm.dispatch(CommandCenterIntent.PublishNewStructure)

        repo.observeStructures().test {
            val structures = awaitItem()
            assertEquals(4, structures.size)
            assertTrue(structures.any { it.summary.structureCode == "DM-03" })
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(vm.state.value.statusBanner.orEmpty().contains("DM-03"))
    }

    @Test
    fun `navigation back stack resolves expected parent routes across all screens`() {
        assertEquals(
            io.vanguard.strata.app.StrataRoute.StructureHub,
            io.vanguard.strata.app.previousRouteFor(io.vanguard.strata.app.StrataRoute.BlueprintWorkspace("struct-br-204"))
        )
        assertEquals(
            io.vanguard.strata.app.StrataRoute.BlueprintWorkspace("struct-br-204"),
            io.vanguard.strata.app.previousRouteFor(io.vanguard.strata.app.StrataRoute.Diagnostics("struct-br-204"))
        )
        assertEquals(
            io.vanguard.strata.app.StrataRoute.BlueprintWorkspace("struct-br-204"),
            io.vanguard.strata.app.previousRouteFor(io.vanguard.strata.app.StrataRoute.CrackMarkup("struct-br-204"))
        )
        assertEquals(
            io.vanguard.strata.app.StrataRoute.BlueprintWorkspace("struct-br-204"),
            io.vanguard.strata.app.previousRouteFor(io.vanguard.strata.app.StrataRoute.ChecklistSealer("struct-br-204"))
        )
        assertEquals(
            io.vanguard.strata.app.StrataRoute.StructureHub,
            io.vanguard.strata.app.previousRouteFor(io.vanguard.strata.app.StrataRoute.OutboxConflict)
        )
        assertEquals(
            io.vanguard.strata.app.StrataRoute.StructureHub,
            io.vanguard.strata.app.previousRouteFor(io.vanguard.strata.app.StrataRoute.CommandCenter)
        )
        assertEquals(null, io.vanguard.strata.app.previousRouteFor(io.vanguard.strata.app.StrataRoute.StructureHub))
    }
}
