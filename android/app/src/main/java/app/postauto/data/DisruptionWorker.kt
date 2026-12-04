package app.postauto.data

import app.postauto.core.Log
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.postauto.MainActivity
import app.postauto.PostautoApp
import app.postauto.R
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Hourly check for new service alerts touching a favourite (see [DisruptionWatch]): one notification per new alert.
 * Runs only while the setting is on; the first run, right after it is turned on, notifies the alerts active then.
 */
class DisruptionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as PostautoApp
        // Without permission nothing is recorded, so the alerts still active are notified once it is granted.
        if (!app.prefs.disruptionAlerts.value || !canNotify(app)) return Result.success()
        return try {
            val hits = app.graph.disruptions.check()
            if (hits.isNotEmpty()) {
                ensureChannel(app)
                val lang = app.graph.platform.language()
                hits.forEach { post(app, it, lang) }
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The next periodic run tries again.
            Log.w("disruptions", "check failed: ${e::class.simpleName}: ${e.message}")
            Result.success()
        }
    }

    private fun post(context: Context, hit: DisruptionHit, lang: String) {
        val a = hit.alert
        val f = hit.favorite
        val id = ("alert:" + a.id).hashCode()
        val open = PendingIntent.getActivity(
            context,
            id,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_FROM_ID, f.from.id)
                .apply { f.to?.let { putExtra(MainActivity.EXTRA_TO_ID, it.id) } },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = a.title(lang).ifBlank { context.getString(R.string.disruption_title) }
        val text = a.text(lang)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSubText(f.from.name + (f.to?.let { " → " + it.name } ?: ""))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(id, n)
        } catch (e: SecurityException) {
            Log.w("disruptions", "notification not allowed: ${e::class.simpleName}: ${e.message}")
        }
    }

    companion object {
        private const val WORK = "disruptions-hourly"
        private const val CHANNEL = "disruptions"

        fun canNotify(context: Context): Boolean = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        private fun ensureChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.disruption_channel), NotificationManager.IMPORTANCE_DEFAULT),
            )
        }

        /** Starts the hourly check when [on] (an existing schedule is kept), else cancels it. Called at app start too. */
        fun sync(context: Context, on: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!on) {
                wm.cancelUniqueWork(WORK)
                return
            }
            val req = PeriodicWorkRequestBuilder<DisruptionWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
