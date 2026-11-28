package io.vanguard.strata.android

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.vanguard.strata.client.sync.SyncEngine
import io.vanguard.strata.contracts.StrataResult
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class OutboxSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params), KoinComponent {
    private val syncEngine: SyncEngine by inject()

    override suspend fun doWork(): Result {
        return when (val flushResult = syncEngine.onConnectivityRestored()) {
            is StrataResult.Success -> {
                if (flushResult.data.deferredRetryCount > 0) Result.retry() else Result.success()
            }
            is StrataResult.Failure -> Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "vanguard_strata_outbox_sync"

        fun enqueueConnectedSync(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<OutboxSyncWorker>()
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
