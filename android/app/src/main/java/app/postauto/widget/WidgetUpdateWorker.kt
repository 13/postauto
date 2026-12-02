package app.postauto.widget

import android.content.Context
import app.postauto.PostautoApp
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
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
            DeparturesWidget.refreshAll(applicationContext)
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

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<WidgetUpdateWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun cancel(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(NAME)

        /** Loads these widgets now, in the background. */
        fun refreshNow(context: Context, ids: Collection<GlanceId>) {
            if (ids.isEmpty()) return
            val manager = GlanceAppWidgetManager(context)
            val appWidgetIds = ids.map(manager::getAppWidgetId).toIntArray()
            val req = OneTimeWorkRequestBuilder<WidgetUpdateWorker>().setInputData(workDataOf(KEY_IDS to appWidgetIds)).build()
            WorkManager.getInstance(context).enqueue(req)
        }
    }
}
