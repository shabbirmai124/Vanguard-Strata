package io.vanguard.strata.app

import app.cash.sqldelight.db.SqlDriver
import io.vanguard.strata.client.database.DatabaseIntegrityReport
import io.vanguard.strata.client.database.LocalLedgerRepository
import io.vanguard.strata.client.database.StrataDriverFactory
import io.vanguard.strata.client.model.CredentialStore
import io.vanguard.strata.client.network.KtorStrataRemoteApi
import io.vanguard.strata.client.network.LocalFileStreamer
import io.vanguard.strata.client.network.StrataRemoteApi
import io.vanguard.strata.client.network.createPlatformFileStreamer
import io.vanguard.strata.client.sync.BackoffCalculator
import io.vanguard.strata.client.sync.SyncEngine
import io.vanguard.strata.client.telemetry.MediaCaptureBridge
import io.vanguard.strata.client.telemetry.StructuralSignalProcessor
import io.vanguard.strata.client.telemetry.StructuralTelemetrySource
import io.vanguard.strata.commandcenter.CommandCenterViewModel
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.contracts.SystemStrataClock
import io.vanguard.strata.field.ActiveInspectionCoordinator
import io.vanguard.strata.field.AuthViewModel
import io.vanguard.strata.field.BlueprintWorkspaceViewModel
import io.vanguard.strata.field.BootIntegrityViewModel
import io.vanguard.strata.field.ChecklistSealerViewModel
import io.vanguard.strata.field.CrackMarkupViewModel
import io.vanguard.strata.field.DiagnosticsViewModel
import io.vanguard.strata.field.OutboxConflictViewModel
import io.vanguard.strata.field.StructureHubViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import org.koin.core.module.Module
import org.koin.dsl.module

fun strataSharedClientModule(
    serverBaseUrl: String,
    driverFactory: StrataDriverFactory,
    credentialStoreProvider: (Json) -> CredentialStore,
    telemetrySourceProvider: () -> StructuralTelemetrySource,
    mediaCaptureProvider: () -> MediaCaptureBridge
): Module = module {
    single {
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
    single<StrataClock> { SystemStrataClock() }
    single { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    single { driverFactory }
    single<SqlDriver> { get<StrataDriverFactory>().createDriver() }
    single<LocalFileStreamer> { createPlatformFileStreamer() }
    single<CredentialStore> { credentialStoreProvider(get()) }
    single {
        val streamer = get<LocalFileStreamer>()
        LocalLedgerRepository(
            driver = get(),
            clock = get(),
            json = get(),
            fileSizeProvider = { path -> streamer.fileSize(path) }
        )
    }
    single<StrataRemoteApi> {
        KtorStrataRemoteApi(
            baseUrl = serverBaseUrl,
            credentialStore = get(),
            fileStreamer = get(),
            json = get()
        )
    }
    single { BackoffCalculator() }
    single { SyncEngine(get(), get(), get(), get()) }
    single { StructuralSignalProcessor() }
    single<StructuralTelemetrySource> { telemetrySourceProvider() }
    single<MediaCaptureBridge> { mediaCaptureProvider() }
    single { ActiveInspectionCoordinator(get(), get(), get(), get()) }

    single {
        val factory = get<StrataDriverFactory>()
        val driver = get<SqlDriver>()
        val probe: suspend () -> DatabaseIntegrityReport = { factory.verifyIntegrity(driver) }
        BootIntegrityViewModel(probe, get(), get())
    }
    single { AuthViewModel(get(), get(), get(), get(), get(), get()) }
    single { StructureHubViewModel(get(), get(), get(), get(), get(), get()) }
    single { BlueprintWorkspaceViewModel(get(), get(), get()) }
    single { DiagnosticsViewModel(get(), get(), get(), get(), get()) }
    single { CrackMarkupViewModel(get(), get(), get()) }
    single { ChecklistSealerViewModel(get(), get(), get()) }
    single { OutboxConflictViewModel(get(), get(), get()) }
    single { CommandCenterViewModel(get(), get(), get(), get(), get()) }

    single {
        StrataAppDependencies(
            bootViewModel = get(),
            authViewModel = get(),
            structureHubViewModel = get(),
            blueprintViewModel = get(),
            diagnosticsViewModel = get(),
            crackMarkupViewModel = get(),
            checklistSealerViewModel = get(),
            outboxConflictViewModel = get(),
            commandCenterViewModel = get()
        )
    }
}
