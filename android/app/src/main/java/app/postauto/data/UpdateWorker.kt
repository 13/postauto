package app.postauto.data

import app.postauto.core.*
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.postauto.PostautoApp
import app.postauto.R
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/** Downloads + imports the offline timetable in the background. */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val store = (applicationContext as PostautoApp).repository.store
        val force = inputData.getBoolean(KEY_FORCE, false)
        if (shouldRunInForeground(force, runAttemptCount)) {
            try {
                setForeground(updateForegroundInfo(applicationContext, NOTIFICATION_ID, null))
            } catch (e: IllegalStateException) {
                // Background start of a foreground service is not allowed (API 31+): carry on as plain background work.
                Log.w("timetable", "cannot run update in the foreground: ${e::class.simpleName}: ${e.message}")
            }
        }
        return try {
            store.update(force)
            refreshAlertsQuietly()
            Result.success()
        } catch (e: CancellationException) {
            // Stopped by WorkManager (e.g. constraints changed): it reschedules us itself.
            val reason = if (Build.VERSION.SDK_INT >= 31) stopReason else null
            if (shouldMarkInterrupted(Build.VERSION.SDK_INT, reason, store.progress.value != null)) store.markInterrupted()
            throw e
        } catch (e: Exception) {
            Log.w("timetable", "update failed (attempt ${runAttemptCount + 1}): ${e::class.simpleName}: ${e.message}")
            if (shouldRetry(e, runAttemptCount)) Result.retry() else Result.failure()
        }
    }

    /** Required for expedited work below API 31. */
    override suspend fun getForegroundInfo(): ForegroundInfo = updateForegroundInfo(applicationContext, NOTIFICATION_ID, null)

    /** Keeps the stored alerts fresh; never changes the outcome of the work. */
    private suspend fun refreshAlertsQuietly() {
        try {
            (applicationContext as PostautoApp).repository.refreshAlerts()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("alerts", "refresh failed: ${e::class.simpleName}: ${e.message}")
        }
    }

    companion object {
        private const val KEY_FORCE = "force"
        private const val PERIODIC = "timetable-weekly"
        private const val NOW = "timetable-now"
        private const val NOTIFICATION_ID = 0x7475

        /**
         * Daily, but the 155 MB download stays weekly: [TimetableStore.isStale] lets a run through only after 6 days,
         * or after a day while the timetable ends soon, and then only a changed feed is downloaded. (The work keeps
         * its old unique name, so the weekly job of earlier versions is replaced, not left running next to it.)
         */
        fun schedulePeriodic(context: Context, wifiOnly: Boolean) {
            val req = PeriodicWorkRequestBuilder<UpdateWorker>(1, TimeUnit.DAYS)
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
                .apply { if (anyNetwork) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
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

/** A user-requested run, or a retry (the previous run was stopped), must outlive WorkManager's 10-minute limit. */
internal fun shouldRunInForeground(force: Boolean, attempt: Int): Boolean = force || attempt > 0

/**
 * A transient failure (network, storage) is retried up to three times. A rejected feed is not: it is deterministic,
 * so a retry would download ~70 MB again for the same verdict, and each retry of a [FeedRejected] for shrinking would
 * count towards the shrink rule's acceptance on the third attempt, which only the user's own taps may reach.
 */
internal fun shouldRetry(e: Exception, attempt: Int): Boolean = e !is FeedRejected && attempt < 3

private const val CHANNEL = "timetable"

internal fun updateForegroundInfo(context: Context, id: Int, progress: Float?): ForegroundInfo {
    val nm = context.getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(
        NotificationChannel(CHANNEL, context.getString(R.string.update_channel), NotificationManager.IMPORTANCE_LOW),
    )
    val n = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(context.getString(R.string.update_notification))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setProgress(100, ((progress ?: 0f) * 100).toInt(), progress == null)
        .build()
    return if (Build.VERSION.SDK_INT >= 29) {
        ForegroundInfo(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    } else {
        ForegroundInfo(id, n)
    }
}

/**
 * Only a stop by the system deserves "will be retried". Below API 31 the reason is unknown, and a cancel by the app
 * (REPLACE by "Download now") is the user's own doing. Another running update means this worker is stale.
 */
internal fun shouldMarkInterrupted(sdk: Int, stopReason: Int?, otherUpdateRunning: Boolean): Boolean =
    sdk >= 31 && stopReason != null && stopReason != WorkInfo.STOP_REASON_CANCELLED_BY_APP && !otherUpdateRunning
