package app.postauto

import app.postauto.core.Log
import app.postauto.data.AppGraph
import app.postauto.data.notificationsAllowed
import app.postauto.data.postDisruption
import app.postauto.data.IosPlatform
import app.postauto.data.IosReminderAlarms
import app.postauto.presentation.AppActions
import app.postauto.presentation.MainViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import platform.UIKit.UIApplication
import kotlin.concurrent.AtomicLong
import platform.UIKit.UIBackgroundTaskInvalid

/** Entry point for the SwiftUI app: `IosApp.shared.start()`, then `IosApp.shared.viewModel`. */
@Suppress("unused")
object IosApp {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val alarms = IosReminderAlarms()

    private val graph: AppGraph by lazy {
        AppGraph(IosPlatform(), alarms).also { alarms.lookup = it.reminders::find }
    }

    val viewModel: MainViewModel by lazy { MainViewModel(graph, Actions) }

    private var started = false

    /** Call once at launch (main thread): opens the database and fetches the timetable if missing or older than 6 days. */
    fun start() {
        if (started) return
        started = true
        alarms.refreshAuthorization()
        scope.launch {
            graph.repository.init()
            // No background scheduler on iOS: refresh at start when needed. The first download must survive the
            // app being backgrounded right after launch, so it runs inside a background task.
            val app = UIApplication.sharedApplication
            // begin/endBackgroundTask are documented thread-safe; whichever side (expiration handler or finally) gets
            // the id first ends the task, the other sees Invalid.
            val task = AtomicLong(UIBackgroundTaskInvalid.toLong())
            fun end() {
                val id = task.getAndSet(UIBackgroundTaskInvalid.toLong())
                if (id != UIBackgroundTaskInvalid.toLong()) app.endBackgroundTask(id.toULong())
            }
            task.value = app.beginBackgroundTaskWithExpirationHandler { end() }.toLong()
            try {
                update(force = false)
            } finally {
                end()
            }
        }
    }

    /** The app came back to the foreground: fetch the timetable if it got older than 6 days meanwhile (no background refresh on iOS). */
    fun resumed() {
        if (!started) return
        scope.launch { update(force = false) }
    }

    /** After the user answered the notification permission prompt. */
    fun notificationPermissionChanged() = alarms.refreshAuthorization()

    /** The disruption-alerts setting, for scheduling the background refresh at launch. */
    val disruptionAlertsOn: Boolean get() = graph.prefs.disruptionAlerts.value

    /**
     * The background app refresh: checks for new service alerts touching a favourite and posts one notification for
     * each (see [app.postauto.data.DisruptionWatch]). Does nothing while the setting is off or notifications are not
     * allowed (nothing is recorded then). Never throws (except cancellation, when iOS ends the task).
     */
    suspend fun checkDisruptions() {
        try {
            if (!graph.prefs.disruptionAlerts.value || !notificationsAllowed()) return
            val hits = graph.disruptions.check()
            val lang = graph.platform.language()
            hits.forEach { postDisruption(it, lang) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("disruptions", "check failed: $e")
        }
    }

    private suspend fun update(force: Boolean) {
        try {
            graph.store.update(force)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("timetable", "update failed: $e")
        }
    }

    private object Actions : AppActions {
        override fun downloadTimetable() {
            scope.launch { update(force = true) }
        }

        override fun wifiOnlyChanged(wifiOnly: Boolean) = Unit

        override fun favoritesChanged() = Unit
    }
}
