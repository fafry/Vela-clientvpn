package com.velavpn.client.core.vpn

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.velavpn.client.data.prefs.AppPrefsStore
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Periodically refreshes Xray `geoip.dat`/`geosite.dat` and cached sing-box `.srs` rule-sets
 * over unmetered networks when battery is not low.
 */
@HiltWorker
class GeoAssetSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val xrayAssetManager: XrayAssetManager,
    private val ruleSetManager: RuleSetManager,
    private val prefsStore: AppPrefsStore,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!prefsStore.autoUpdateGeoEnabled) {
            return Result.success()
        }
        return try {
            val geoResult = xrayAssetManager.downloadLatestGeoAssets()
            val srsResult = ruleSetManager.refreshCachedRuleSets()

            if (geoResult.isSuccess || srsResult.isSuccess) {
                prefsStore.lastGeoAutoSyncAtMs = System.currentTimeMillis()
                VpnRuntimeState.appendLog(
                    "GeoAssetSyncWorker completed (geo=${geoResult.isSuccess}, srs=${srsResult.getOrDefault(0)})",
                    LogSource.APP,
                )
            }

            if (geoResult.isFailure && srsResult.isFailure) {
                val err = geoResult.exceptionOrNull() ?: srsResult.exceptionOrNull()
                VpnRuntimeState.appendLog(
                    "GeoAssetSyncWorker failed (attempt ${runAttemptCount + 1}/$MAX_ATTEMPTS): ${err?.message}",
                    LogSource.APP,
                )
                if (runAttemptCount + 1 < MAX_ATTEMPTS) Result.retry() else Result.failure()
            } else if (geoResult.isFailure && runAttemptCount + 1 < MAX_ATTEMPTS) {
                Result.retry()
            } else {
                Result.success()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            VpnRuntimeState.appendLog(
                "GeoAssetSyncWorker error (attempt ${runAttemptCount + 1}/$MAX_ATTEMPTS): ${t.message}",
                LogSource.APP,
            )
            if (runAttemptCount + 1 < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "vela_geo_asset_sync"
        const val INTERVAL_DAYS = 7L
        const val MAX_ATTEMPTS = 3

        private val syncConstraints: Constraints
            get() = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresBatteryNotLow(true)
                .build()

        fun schedule(
            context: Context,
            policy: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.KEEP,
        ) {
            val req = PeriodicWorkRequestBuilder<GeoAssetSyncWorker>(INTERVAL_DAYS, TimeUnit.DAYS)
                .setConstraints(syncConstraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                policy,
                req,
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
        }

        fun syncSchedule(
            context: Context,
            enabled: Boolean,
            policy: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.KEEP,
        ) {
            if (enabled) schedule(context, policy) else cancel(context)
        }
    }
}
