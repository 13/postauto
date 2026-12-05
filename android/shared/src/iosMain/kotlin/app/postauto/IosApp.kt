package app.postauto

import app.postauto.core.Log
import app.postauto.core.nowLocal
import app.postauto.data.AppGraph
import app.postauto.data.WIDGET_LOAD_TIMEOUT_MS
import app.postauto.data.notificationsAllowed
import app.postauto.data.postDisruption
import app.postauto.data.IosPlatform
import app.postauto.data.IosReminderAlarms
import app.postauto.presentation.AppActions
import app.postauto.presentation.MainViewModel
import app.postauto.presentation.RideActivity
import app.postauto.presentation.UiState
import app.postauto.presentation.WidgetSnapshot
import app.postauto.presentation.reminderLiveTimes
import app.postauto.presentation.reminderTime
import app.postauto.core.secondsUntil
import kotlin.time.Clock
import app.postauto.presentation.widgetFavorite
import app.postauto.presentation.widgetSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import platform.UIKit.UIApplication
import kotlin.concurrent.AtomicLong
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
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

    /**
     * Set by Swift before [start]: writes the widget snapshot (JSON) into the App Group container and reloads the
     * widget timelines. Called on the main thread, only when the snapshot changed.
     */
    var widgetSink: ((String) -> Unit)? = null

    /** Set by Swift before [start]: a reminder's live time changed, so its Live Activity should follow. Main thread. */
    var ridesChanged: (() -> Unit)? = null

    /** Main thread only. */
    private var widgetWritten: String? = null

    /** Reminder keys whose trip the live data on screen showed as cancelled. Main thread only. */
    private var cancelledRides: Set<String> = emptySet()

    /** Call once at launch (main thread): opens the database and fetches the timetable if missing or older than 6 days. */
    fun start() {
        if (started) return
        started = true
        alarms.refreshAuthorization()
        watchBoard(viewModel.state)
        scope.launch {
            graph.repository.init()
            refreshWidget(force = false)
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

    /** The app came back to the foreground: fetch the timetable if it is due meanwhile (see [TimetableStore.isStale]; no background refresh on iOS). */
    fun resumed() {
        if (!started) return
        scope.launch { update(force = false) }
        refreshWidget(force = false)
    }

    /**
     * Loads the widget's favourite (live data, else the offline timetable) and hands the snapshot to [widgetSink]:
     * at launch, back in the foreground and when the favourites change. Only while the app runs: iOS gives no
     * reliable way to fetch for a widget in the background. Without [force], skipped when a load ran in the last
     * two minutes (launch and the first "active" come together).
     */
    fun refreshWidget(force: Boolean = true) {
        scope.launch(Dispatchers.Main) {
            if (widgetLoading) {
                if (force) widgetAgain = true
                return@launch
            }
            if (!force && widgetLoadedAt?.let { it.elapsedNow() < 2.minutes } == true) return@launch
            widgetLoading = true
            try {
                do {
                    widgetAgain = false
                    loadWidget()
                    widgetLoadedAt = TimeSource.Monotonic.markNow()
                } while (widgetAgain)
            } finally {
                widgetLoading = false
            }
        }
    }

    // Main thread only.
    private var widgetLoading = false
    private var widgetAgain = false
    private var widgetLoadedAt: TimeSource.Monotonic.ValueTimeMark? = null

    private suspend fun loadWidget() {
        try {
            graph.repository.awaitReady()
            val f = widgetFavorite(graph.prefs.favorites.value, graph.prefs.lastSearch)
            val snapshot = if (f == null) WidgetSnapshot.EMPTY else withTimeout(WIDGET_LOAD_TIMEOUT_MS) {
                val repo = graph.repository
                val to = f.to
                if (to == null) {
                    val b = repo.departures(f.from.id, null, limit = if (f.lines.isEmpty()) 16 else 60)
                    widgetSnapshot(f, b.items, emptyList(), b.source, b.fetchedAt, b.delaysAt, nowLocal())
                } else {
                    val b = repo.connections(f.from.id, to.id, null)
                    widgetSnapshot(f, emptyList(), b.items, b.source, b.fetchedAt, b.delaysAt, nowLocal())
                }
            }
            publishWidget(snapshot)
        } catch (e: TimeoutCancellationException) {
            Log.w("widget", "load timed out")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("widget", "load failed: $e")
        }
    }

    /** Main thread. */
    private fun publishWidget(s: WidgetSnapshot) {
        val json = s.json()
        if (json == widgetWritten) return
        widgetWritten = json
        widgetSink?.invoke(json)
    }

    /**
     * The board on screen feeds the widget (when it is the widget's favourite: a refresh there updates the widget too)
     * and the Live Activities (new live times of rides with a reminder).
     */
    private fun watchBoard(states: StateFlow<UiState>) {
        scope.launch(Dispatchers.Main) {
            states.collect { s ->
                val from = s.from ?: return@collect
                val source = s.source ?: return@collect
                val fetchedAt = s.fetchedAt ?: return@collect
                if (s.time != null || s.loading) return@collect // a chosen time is not "next departures"
                if (s.to == null) noteLiveTimes(from.id, s)
                val f = widgetFavorite(graph.prefs.favorites.value, graph.prefs.lastSearch) ?: return@collect
                if (f.from.id != from.id || f.to?.id != s.to?.id) return@collect
                publishWidget(widgetSnapshot(f, s.departures, s.connections, source, fetchedAt, s.delaysAt, nowLocal()))
            }
        }
    }

    /** Main thread, like the reminder toggles, so a reminder removed meanwhile is not written back. */
    private fun noteLiveTimes(stationId: String, s: UiState) {
        val reminders = graph.reminders
        val times = reminderLiveTimes(reminders.all(), stationId, s.departures)
        if (times.isEmpty()) return
        var changed = false
        times.forEach { (key, t) -> if (reminders.noteEstimate(key, t.at)) changed = true }
        val cancelled = (cancelledRides - times.keys) + times.filterValues { it.cancelled }.keys
        if (cancelled != cancelledRides) {
            cancelledRides = cancelled
            changed = true
        }
        if (changed) ridesChanged?.invoke()
    }

    /** The rides with a departure reminder that should show a Live Activity now (Swift starts, updates, ends them). */
    fun rideActivities(): List<RideActivity> = app.postauto.presentation.rideActivities(graph.reminders.all(), cancelledRides, nowLocal())

    /** After the user answered the notification permission prompt. */
    fun notificationPermissionChanged() = alarms.refreshAuthorization()

    /**
     * Seconds until the next background refresh should run, or -1 for none: in an hour for disruption alerts, sooner
     * when a reminder rings within the next hour or two (20 minutes before it, when live data is meaningful). iOS
     * treats it as "not before" and decides itself.
     */
    fun backgroundRefreshDelay(): Long {
        val now = nowLocal()
        val hour = 60L * 60
        val reminder = graph.reminders.all().map { reminderTime(it) }.filter { it > now }.minOrNull()
            ?.let { maxOf(5L * 60, secondsUntil(Clock.System.now(), it) - 20L * 60) }
        val disruptions = if (graph.prefs.disruptionAlerts.value) hour else null
        return listOfNotNull(reminder, disruptions).minOrNull() ?: -1
    }

    /**
     * The background app refresh: live times of reminders due soon (their notifications move with a delay), then
     * service alerts. Main thread. Never throws (except cancellation, when iOS ends the task).
     */
    suspend fun backgroundRefresh() {
        try {
            if (graph.reminders.followLive()) ridesChanged?.invoke()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("reminder", "background check failed: $e")
        }
        checkDisruptions()
    }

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

        override fun favoritesChanged() = refreshWidget()
    }
}
