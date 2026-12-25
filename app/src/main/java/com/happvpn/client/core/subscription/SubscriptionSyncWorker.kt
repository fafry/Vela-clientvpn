package com.happvpn.client.core.subscription

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.happvpn.client.data.db.AppDatabase
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

@HiltWorker
class SubscriptionSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val repository: SubscriptionRepository,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val targetSubId = inputData.getLong(KEY_SUBSCRIPTION_ID, -1L)
        return try {
            if (targetSubId > 0L) {
                repository.refreshSubscription(targetSubId).getOrThrow()
            } else {
                repository.refreshAllSubscriptionsStrict().getOrThrow()
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            Result.retry()
        }
    }

    companion object {
        const val KEY_SUBSCRIPTION_ID = "subscription_id"
        private const val WORK_NAME_PREFIX = "sub_auto_refresh_"
        private const val WORK_NAME_ALL = "sub_auto_refresh_all"

        private val networkConstraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        fun schedulePeriodicForSubscription(
            context: Context,
            subscriptionId: Long,
            intervalHours: Int,
        ) {
            val hours = intervalHours.coerceIn(1, 720).toLong()
            val req = PeriodicWorkRequestBuilder<SubscriptionSyncWorker>(hours, TimeUnit.HOURS)
                .setConstraints(networkConstraints)
                .setInputData(androidx.work.workDataOf(KEY_SUBSCRIPTION_ID to subscriptionId))
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME_PREFIX + subscriptionId,
                ExistingPeriodicWorkPolicy.UPDATE,
                req,
            )
        }

        fun scheduleGlobalFallback(context: Context, intervalHours: Int = 12) {
            val hours = intervalHours.coerceIn(1, 720).toLong()
            val req = PeriodicWorkRequestBuilder<SubscriptionSyncWorker>(hours, TimeUnit.HOURS)
                .setConstraints(networkConstraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME_ALL,
                ExistingPeriodicWorkPolicy.KEEP,
                req,
            )
        }

        fun cancelForSubscription(context: Context, subscriptionId: Long) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME_PREFIX + subscriptionId)
        }
    }
}
