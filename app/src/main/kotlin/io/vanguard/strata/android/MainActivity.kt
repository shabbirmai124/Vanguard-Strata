package io.vanguard.strata.android

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.vanguard.strata.app.StrataAppDependencies
import io.vanguard.strata.app.VanguardStrataRoot
import io.vanguard.strata.client.sync.SyncEngine
import io.vanguard.strata.client.telemetry.MediaCaptureBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

class MainActivity : ComponentActivity() {
    private val appDependencies: StrataAppDependencies by inject()
    private val syncEngine: SyncEngine by inject()
    private val mediaCaptureBridge: MediaCaptureBridge by inject()
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val isForegroundStarted = MutableStateFlow(false)
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (mediaCaptureBridge.hasCameraPermission()) {
            (mediaCaptureBridge as? AndroidCameraMediaBridge)?.bindCameraUseCase(this)
        }
        registerNetworkRestorationCallback()

        setContent {
            val started by isForegroundStarted.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.STARTED)
            var backAction by remember { mutableStateOf<(() -> Unit)?>(null) }
            BackHandler(enabled = backAction != null) {
                backAction?.invoke()
            }
            VanguardStrataRoot(
                deps = appDependencies,
                isHostStarted = started,
                preferCommandCenterForSupervisor = false,
                onBackActionChanged = { action -> backAction = action }
            )
        }
    }

    override fun onStart() {
        super.onStart()
        isForegroundStarted.value = true
    }

    override fun onStop() {
        isForegroundStarted.value = false
        super.onStop()
    }

    override fun onDestroy() {
        val callback = networkCallback
        if (callback != null) {
            runCatching { connectivityManager?.unregisterNetworkCallback(callback) }
        }
        activityScope.cancel()
        super.onDestroy()
    }

    private fun registerNetworkRestorationCallback() {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        connectivityManager = manager
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                activityScope.launch {
                    syncEngine.onConnectivityRestored()
                    OutboxSyncWorker.enqueueConnectedSync(this@MainActivity)
                }
            }
        }
        networkCallback = callback
        runCatching { manager.registerNetworkCallback(request, callback) }
    }
}
