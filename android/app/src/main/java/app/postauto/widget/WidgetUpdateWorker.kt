package app.postauto.widget

import android.content.Context
import android.os.PowerManager
import androidx.core.content.edit
import app.postauto.PostautoApp
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Refreshes all widgets every 15 minutes (the shortest interval Android allows), or some widgets right away
 * (↻ tapped, just configured, running out of buses). No network constraint: without a connection the widget
 * falls back to the offline timetable, which keeps it correct.
 */
class WidgetUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val appWidgetIds = inputData.getIntArray(KEY_IDS)
        if (appWidgetIds == null) {
            val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
            val last = lastFetch(applicationContext)
            val ageMin = if (last == 0L) null else (System.currentTimeMillis() - last) / 60_000
            // Screen off (night): no polling; WidgetTicker redraws on wake, and an hour-old fetch is refreshed anyway.
            if (!shouldFetchLive(pm.isInteractive, ageMin)) return Result.success()
            DeparturesWidget.refreshAll(applicationContext)
            applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit { putLong(KEY_LAST_FETCH, System.currentTimeMillis()) }
        } else {
            val manager = GlanceAppWidgetManager(applicationContext)
            // A widget removed in the meantime has no GlanceId any more.
            val ids = appWidgetIds.toList().mapNotNull { runCatching { manager.getGlanceIdBy(it) }.getOrNull() }
            DeparturesWidget.refresh(applicationContext, ids)
        }
        refreshAlertsQuietly() // after the widgets: they must not wait for it
        return Result.success()
    }

    /** Keeps the stored alerts fresh for offline boards; never changes the outcome of the work. */
    private suspend fun refreshAlertsQuietly() {
        try {
            (applicationContext as PostautoApp).repository.refreshAlerts()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val NAME = "widget-refresh"
        private const val KEY_IDS = "app_widget_ids"
        private const val PREFS = "widget_worker"
        private const val KEY_LAST_FETCH = "last_periodic_fetch"

        /** Epoch millis of the last periodic fetch of all widgets; 0 if none yet. */
        private fun lastFetch(context: Context) =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_FETCH, 0L)

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<WidgetUpdateWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun cancel(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(NAME)

        /** Loads these widgets now, in the background. */
        fun refreshNow(context: Context, ids: Collection<GlanceId>) {
            if (ids.isEmpty()) return
            val manager = GlanceAppWidgetManager(context)
            // One refresh per widget at a time; a request while one runs follows it. Not ignored (KEEP): the running
            // one may have stored its result already (it still refreshes the alerts), and the spinner the request put up
            // would stay. No backlog: while a widget loads, its spinner replaces the refresh button.
            ids.map(manager::getAppWidgetId).forEach { id ->
                val one = OneTimeWorkRequestBuilder<WidgetUpdateWorker>().setInputData(workDataOf(KEY_IDS to intArrayOf(id))).build()
                WorkManager.getInstance(context).enqueueUniqueWork("widget-now-$id", ExistingWorkPolicy.APPEND_OR_REPLACE, one)
            }
        }
    }
}
