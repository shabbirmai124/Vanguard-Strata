package io.vanguard.strata.android

import android.app.Application
import io.vanguard.strata.app.strataSharedClientModule
import io.vanguard.strata.client.database.StrataDriverFactory
import io.vanguard.strata.client.network.AndroidKeystoreCredentialStore
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin

class StrataApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching { stopKoin() }
        val serverUrl = DEFAULT_ANDROID_SERVER_URL
        startKoin {
            androidContext(this@StrataApplication)
            modules(
                strataSharedClientModule(
                    serverBaseUrl = serverUrl,
                    driverFactory = StrataDriverFactory(this@StrataApplication),
                    credentialStoreProvider = { json -> AndroidKeystoreCredentialStore(this@StrataApplication, json) },
                    telemetrySourceProvider = { AndroidStructuralSensorManager(this@StrataApplication) },
                    mediaCaptureProvider = { AndroidCameraMediaBridge(this@StrataApplication) }
                )
            )
        }
        OutboxSyncWorker.enqueueConnectedSync(this)
    }

    companion object {
        private const val DEFAULT_ANDROID_SERVER_URL = "http://10.0.2.2:8080"
    }
}
