package dev.ehssan.parcels

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Periodically asks DHL about every waiting parcel, in the background, even while the app
 *  isn't open — so a parcel handed over without pressing "mark as delivered" still gets flagged. */
class DhlWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        val db = Db(applicationContext)
        val found = Dhl.checkPending(applicationContext, db)
        for (p in found) {
            Sync.push(applicationContext, p)
            Notify.deliveredByDhl(applicationContext, p)
        }
        return Result.success()
    }

    companion object {
        private const val NAME = "dhl_check"

        fun schedule(ctx: Context) {
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val req = PeriodicWorkRequestBuilder<DhlWorker>(3, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun cancel(ctx: Context) {
            WorkManager.getInstance(ctx).cancelUniqueWork(NAME)
        }
    }
}
