package app.postauto

import android.app.Application
import android.os.Build
import android.os.StrictMode
import androidx.core.content.edit
import androidx.glance.appwidget.GlanceAppWidgetManager
import app.postauto.widget.DeparturesWidgetReceiver
import app.postauto.data.AndroidPlatform
import app.postauto.data.AndroidReminderAlarms
import app.postauto.data.AppGraph
import app.postauto.data.DisruptionWorker
import app.postauto.data.FavoriteShortcuts
import app.postauto.data.Prefs
import app.postauto.data.Reminders
import app.postauto.data.Repository
import app.postauto.data.UpdateWorker
import app.postauto.data.Updater
import app.postauto.core.UpdateChecker
import app.postauto.core.sharedHttpClient
import app.postauto.update.AndroidApkInstaller
import okio.Path.Companion.toPath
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

    /** In-app update from GitHub releases; null in a build without it (-Ppostauto.selfUpdate=false). */
    val updater: Updater? by lazy {
        if (!BuildConfig.SELF_UPDATE) return@lazy null
        Updater(
            prefs = prefs,
            checker = UpdateChecker(sharedHttpClient, BuildConfig.UPDATE_URL),
            currentVersion = BuildConfig.VERSION_NAME,
            isOnline = graph.platform::isOnline,
            dir = cacheDir.path.toPath() / "updates",
            installer = AndroidApkInstaller(this),
            scope = appScope,
        )
    }

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) enableStrictMode()
        AndroidReminderAlarms.ensureChannel(this)
        graph = AppGraph(AndroidPlatform(this), AndroidReminderAlarms(this))
        appScope.launch {
            repository.init()
            reminders.restoreMissing()
            UpdateWorker.schedulePeriodic(this@PostautoApp, prefs.wifiOnly.value)
            DisruptionWorker.sync(this@PostautoApp, prefs.disruptionAlerts.value)
            // First launch: fetch the timetable as soon as Wi-Fi is available (user can force it on mobile data). Also
            // when it is due (e.g. it ends soon and was not checked today): a size request unless the feed changed.
            if (repository.store.isStale()) UpdateWorker.runNow(this@PostautoApp, anyNetwork = false, force = false)
        }
        appScope.launch { publishWidgetPreview() }
        appScope.launch { FavoriteShortcuts.update(this@PostautoApp, prefs.favorites.value) }
    }

    /**
     * Debug builds only: log (never crash on) disk/network use on the main thread and leaked closeables.
     *
     * Known, accepted violations (cold start, board, details sheet and settings checked on API 35; the
     * board, sheet and settings screens log none). All are in Application.onCreate while the app graph is built:
     * - AndroidPlatform.<init> getDatabasePath/getCacheDir: a directory-exists check, ~1 ms, the graph needs the paths.
     * - AndroidPlatform.settings (x3, AppGraph) and Prefs.readFavorites: the first SharedPreferences load; the
     *   UI reads these values on its first frame, so they cannot move off the main thread without restructuring.
     */
    private fun enableStrictMode() {
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog().build(),
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().detectLeakedSqlLiteObjects().penaltyLog().build(),
        )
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
