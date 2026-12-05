package app.postauto.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import app.postauto.PostautoApp
import app.postauto.core.ZONE
import app.postauto.core.nowLocal
import kotlinx.coroutines.launch
import kotlinx.datetime.toInstant

/**
 * Redraws the widgets when they would next look different (a bus leaves, live data turns stale, a spinner runs out), without
 * loading anything. The alarm does not wake the phone: if the screen is off it fires when the phone next wakes,
 * which is when someone could look at the widget anyway.
 */
object WidgetTicker {
    private fun intent(context: Context) = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, WidgetTickReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    suspend fun schedule(context: Context) {
        val now = nowLocal()
        val nowMs = System.currentTimeMillis()
        val next = GlanceAppWidgetManager(context).getGlanceIds(DeparturesWidget::class.java).flatMap { id ->
            val p = getAppWidgetState(context, PreferencesGlanceStateDefinition, id)
            listOf(
                WidgetState.data(p, WidgetState.resolve(context, p))?.nextChange(now)?.toInstant(ZONE)?.toEpochMilliseconds(),
                loadingEndsAt(p[WidgetKeys.LOADING_SINCE], nowMs),
            )
        }.filterNotNull().minOrNull()
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = intent(context)
        if (next == null) {
            am.cancel(pi)
            return
        }
        val ms = next
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setExact(AlarmManager.RTC, ms, pi)
        } else {
            am.set(AlarmManager.RTC, ms, pi)
        }
    }

    fun cancel(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(intent(context))
    }
}

class WidgetTickReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext as PostautoApp
        app.appScope.launch {
            try {
                DeparturesWidget.redrawAll(app)
            } finally {
                pending.finish()
            }
        }
    }
}
