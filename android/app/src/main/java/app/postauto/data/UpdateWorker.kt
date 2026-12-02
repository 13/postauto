package app.postauto.data

import app.postauto.core.*
import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.postauto.PostautoApp
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/** Downloads + imports the offline timetable in the background. */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val store = (applicationContext as PostautoApp).repository.store
        val force = inputData.getBoolean(KEY_FORCE, false)
        return try {
            store.update(force)
            refreshAlertsQuietly()
            Result.success()
        } catch (e: CancellationException) {
            throw e // stopped by WorkManager (e.g. constraints changed): it reschedules us itself
        } catch (e: Exception) {
            Log.w(TAG, "timetable update failed (attempt ${runAttemptCount + 1})", e)
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    /** Keeps the stored alerts fresh; never changes the outcome of the work. */
    private suspend fun refreshAlertsQuietly() {
        try {
            (applicationContext as PostautoApp).repository.refreshAlerts()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "alert refresh failed", e)
        }
    }

    companion object {
        private const val TAG = "postauto"
        private const val KEY_FORCE = "force"
        private const val PERIODIC = "timetable-weekly"
        private const val NOW = "timetable-now"

        fun schedulePeriodic(context: Context, wifiOnly: Boolean) {
            val req = PeriodicWorkRequestBuilder<UpdateWorker>(7, TimeUnit.DAYS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true)
                        .setRequiresStorageNotLow(true)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        /** One-off update; [anyNetwork] = user explicitly asked, so mobile data is fine. */
        fun runNow(context: Context, anyNetwork: Boolean, force: Boolean = true) {
            val req = OneTimeWorkRequestBuilder<UpdateWorker>()
                .setInputData(workDataOf(KEY_FORCE to force))
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(if (anyNetwork) NetworkType.CONNECTED else NetworkType.UNMETERED)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                NOW,
                // An explicit request must not wait behind the automatic Wi-Fi-only job.
                if (anyNetwork) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                req,
            )
        }
    }
}
