package app.postauto

import android.app.Application
import android.os.Build
import androidx.core.content.edit
import androidx.glance.appwidget.GlanceAppWidgetManager
import app.postauto.widget.DeparturesWidgetReceiver
import app.postauto.data.AndroidPlatform
import app.postauto.data.AndroidReminderAlarms
import app.postauto.data.AppGraph
import app.postauto.data.Prefs
import app.postauto.data.Reminders
import app.postauto.data.Repository
import app.postauto.data.UpdateWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PostautoApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var graph: AppGraph
        private set

    val repository: Repository get() = graph.repository
    val prefs: Prefs get() = graph.prefs
    val reminders: Reminders get() = graph.reminders

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(AndroidPlatform(this), AndroidReminderAlarms(this))
        appScope.launch {
            repository.init()
            UpdateWorker.schedulePeriodic(this@PostautoApp, prefs.wifiOnly.value)
            // First launch: fetch the timetable as soon as Wi-Fi is available (user can force it on mobile data).
            if (!repository.store.hasTimetable || repository.store.needsRealtimeIds) UpdateWorker.runNow(this@PostautoApp, anyNetwork = false, force = false)
        }
        appScope.launch { publishWidgetPreview() }
    }

    /** Android 15+: a rendered widget preview for the picker, once per app version (the call is rate-limited). */
    private suspend fun publishWidgetPreview() {
        if (Build.VERSION.SDK_INT < 35) return
        val sp = getSharedPreferences("widget", MODE_PRIVATE)
        val version = packageManager.getPackageInfo(packageName, 0).longVersionCode
        if (sp.getLong("preview_version", -1) == version) return
        val result = runCatching { GlanceAppWidgetManager(this).setWidgetPreviews(DeparturesWidgetReceiver::class) }.getOrNull()
        if (result == GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS) sp.edit { putLong("preview_version", version) }
    }
}
