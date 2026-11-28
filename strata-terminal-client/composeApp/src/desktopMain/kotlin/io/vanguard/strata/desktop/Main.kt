package io.vanguard.strata.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.vanguard.strata.app.StrataAppDependencies
import io.vanguard.strata.app.VanguardStrataRoot
import io.vanguard.strata.app.strataSharedClientModule
import io.vanguard.strata.client.database.StrataDriverFactory
import io.vanguard.strata.client.network.DesktopEncryptedCredentialStore
import io.vanguard.strata.client.telemetry.JvmMediaCaptureBridge
import io.vanguard.strata.client.telemetry.SyntheticTelemetrySource
import org.koin.core.context.startKoin
import java.io.File

private const val DEFAULT_SERVER_URL = "http://localhost:8080"
private const val WINDOW_WIDTH_DP = 1360
private const val WINDOW_HEIGHT_DP = 860

fun main() {
    val baseUrl = System.getenv("STRATA_SERVER_URL") ?: DEFAULT_SERVER_URL
    val homeDir = File(System.getProperty("user.home"), ".vanguard-strata").apply { mkdirs() }
    val dbFile = File(homeDir, "strata_desktop.db")

    val koin = startKoin {
        modules(
            strataSharedClientModule(
                serverBaseUrl = baseUrl,
                driverFactory = StrataDriverFactory("jdbc:sqlite:${dbFile.absolutePath}"),
                credentialStoreProvider = { json -> DesktopEncryptedCredentialStore(json, homeDir) },
                telemetrySourceProvider = { SyntheticTelemetrySource() },
                mediaCaptureProvider = { JvmMediaCaptureBridge(File(homeDir, "media")) }
            )
        )
    }.koin

    val deps = koin.get<StrataAppDependencies>()
    application {
        Window(
            onCloseRequest = ::exitApplication,
            title = "Vanguard Strata // Structural Telemetry & Command Center",
            state = rememberWindowState(width = WINDOW_WIDTH_DP.dp, height = WINDOW_HEIGHT_DP.dp)
        ) {
            VanguardStrataRoot(
                deps = deps,
                isHostStarted = true,
                preferCommandCenterForSupervisor = true
            )
        }
    }
}
