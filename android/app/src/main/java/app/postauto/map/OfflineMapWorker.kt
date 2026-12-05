package app.postauto.map

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.postauto.R
import app.postauto.core.Log
import app.postauto.core.OfflineMapError
import app.postauto.core.OfflineMapProgress
import app.postauto.core.megabytes
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/**
 * Downloads the offline map as a WorkManager job in the foreground (a `dataSync` foreground service with a progress
 * notification and a Pause action). Why WorkManager and not MapLibre's region observer in an own service: the job
 * survives leaving Settings, the app going to the background and the process being killed (WorkManager runs it
 * again and MapLibre goes on with the tiles it has); its network constraint keeps a Wi-Fi-only download off mobile
 * data and stops it when the network goes, then starts it again when the network is back (MapLibre alone would
 * keep retrying in the background with a dead connection, or carry on over mobile data).
 */
class OfflineMapWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private var lastNotified = 0L
    private var inForeground = false

    override suspend fun doWork(): Result {
        try {
            setForeground(foregroundInfo(null))
            inForeground = true
        } catch (e: IllegalStateException) {
            // Started from the background on API 31+ (a retry): carry on as background work.
            Log.w("offlinemap", "cannot run in the foreground: ${e.message}")
        }
        return try {
            OfflineMaps.download(applicationContext) { p -> notifyProgress(p) }
            Result.success()
        } catch (e: CancellationException) {
            // Paused by the user, or the network is gone (WorkManager starts us again when it is back).
            throw e
        } catch (e: NotEnoughSpaceException) {
            // Retrying would only fill the disk again; Settings says "storage" until the user frees space.
            OfflineMaps.failed(OfflineMapError.STORAGE, e.neededBytes)
            Log.w("offlinemap", "download refused: ${e.message}")
            Result.failure()
        } catch (e: IOException) {
            OfflineMaps.failed(if (e is StalledException) OfflineMapError.SERVER else OfflineMapError.CONNECTION)
            Log.w("offlinemap", "download failed (attempt ${runAttemptCount + 1}): ${e::class.simpleName}: ${e.message}")
            if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
        } catch (e: Exception) {
            // A changed style or an unexpected answer: retrying will not help; Settings says so.
            OfflineMaps.failed(OfflineMapError.OTHER)
            Log.w("offlinemap", "download failed: ${e::class.simpleName}: ${e.message}")
            Result.failure()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(null)

    /** Updates the foreground notification, at most once a second (MapLibre reports every resource). */
    private fun notifyProgress(p: OfflineMapProgress) {
        val now = System.currentTimeMillis()
        if (!inForeground || now - lastNotified < 1000) return
        lastNotified = now
        val context = applicationContext
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val info = foregroundInfo(p)
        context.getSystemService(NotificationManager::class.java).notify(info.notificationId, info.notification)
    }

    private fun foregroundInfo(p: OfflineMapProgress?): ForegroundInfo {
        val context = applicationContext
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.offline_map_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val fraction = p?.fraction
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.offline_map_notification))
            .apply { if (p != null) setContentText(context.getString(R.string.offline_map_megabytes, megabytes(p.bytes))) }
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, ((fraction ?: 0f) * 100).toInt(), fraction == null)
            .addAction(0, context.getString(R.string.offline_map_pause), WorkManager.getInstance(context).createCancelPendingIntent(id))
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, n)
        }
    }

    companion object {
        const val WORK = "offline-map"
        private const val CHANNEL = "offline_map"
        private const val NOTIFICATION_ID = 0x6f6d
        private const val MAX_RETRIES = 5

        /** Starts (or resumes, or updates); [wifiOnly]: waits for an unmetered network and stops when it goes. */
        fun start(context: Context, wifiOnly: Boolean) {
            val req = OneTimeWorkRequestBuilder<OfflineMapWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                        .setRequiresStorageNotLow(true)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, req)
        }

        /** Stops the job; what is downloaded stays. */
        fun stop(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK)
        }

        /**
         * The job as Settings shows it: null = none queued or running; else (running, waits for Wi-Fi). A job
         * stopped because its network went is ENQUEUED again: "waiting".
         */
        fun jobs(context: Context): Flow<Pair<Boolean, Boolean>?> =
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(WORK).map { infos ->
                val info = infos.firstOrNull { !it.state.isFinished } ?: return@map null
                val wifi = info.constraints.requiredNetworkType == NetworkType.UNMETERED
                (info.state == WorkInfo.State.RUNNING) to wifi
            }
    }
}
