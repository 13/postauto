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
import app.postauto.presentation.WidgetBundle
import app.postauto.presentation.WidgetSnapshot
import app.postauto.data.Favorite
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val platform = IosPlatform()

    private val graph: AppGraph by lazy {
        AppGraph(platform, alarms).also { alarms.lookup = it.reminders::find }
    }

    val viewModel: MainViewModel by lazy { MainViewModel(graph, Actions) }

    private var started = false

    /**
     * Set by Swift before [start]: writes the widgets' data ([WidgetBundle] JSON) into the App Group container and
     * reloads the widget timelines. Called on the main thread, only when the data changed.
     */
    var widgetSink: ((String) -> Unit)? = null

    /** Set by Swift before [start]: a reminder's live time changed, so its Live Activity should follow. Main thread. */
    var ridesChanged: (() -> Unit)? = null

    /** Main thread only. */
    private var widgetWritten: String? = null

    /** Reminder keys whose trip the live data on screen showed as cancelled. Main thread only. */
    private var cancelledRides: Set<String> = emptySet()

    /**
     * Call once at launch (main thread): opens the database and fetches the timetable if missing or older than 6 days,
     * on Wi-Fi only ([autoUpdate]).
     */
    fun start() {
        if (started) return
        started = true
        alarms.refreshAuthorization()
        watchBoard(viewModel.state)
        scope.launch {
            graph.repository.init()
            refreshWidget(force = false)
            // Wi-Fi came back (or the first network report says it is there): a due update may run now.
            platform.onUnmetered = { scope.launch { autoUpdate() } }
            autoUpdate()
        }
    }

    /** The app came back to the foreground: fetch the timetable if it is due meanwhile (see [TimetableStore.isStale]; no background refresh on iOS). */
    fun resumed() {
        if (!started) return
        scope.launch { autoUpdate() }
        refreshWidget(force = false)
    }

    /**
     * The automatic timetable update (no scheduler on iOS: at launch, back in the foreground, when Wi-Fi returns).
     * As on Android, it waits for Wi-Fi: not on mobile data, a hotspot or in Low Data Mode. "Download now" and
     * "Update now" ([Actions.downloadTimetable]) use any network.
     */
    private suspend fun autoUpdate() {
        if (platform.isCostlyNetwork()) {
            if (graph.store.isStale()) Log.i("timetable", "update due: waiting for Wi-Fi")
            return
        }
        update(force = false)
    }

    /**
     * Loads what the widgets show (live data, else the offline timetable) and hands it to [widgetSink]: the automatic
     * choice ([widgetFavorite]) and every favourite a widget is set to ([setWidgets]). At launch, back in the
     * foreground, when the favourites or the widgets change, and in a background refresh while a widget is on a
     * screen. Without [force], skipped when a load ran in the last two minutes (launch and the first "active" come
     * together).
     */
    fun refreshWidget(force: Boolean = true) {
        scope.launch(Dispatchers.Main) { loadWidgets(force) }
    }

    /** Main thread. One load at a time; a forced request during a load runs after it. */
    private suspend fun loadWidgets(force: Boolean) = widgetMutex.withLock {
        if (!force && widgetLoadedAt?.let { it.elapsedNow() < 2.minutes } == true) return@withLock
        try {
            graph.repository.awaitReady()
            val favorites = graph.prefs.favorites.value
            val auto = widgetFavorite(favorites, graph.prefs.lastSearch)
            val wanted = (listOfNotNull(auto) + favorites.filter { it.key in widgetKeys && it.fitsWidget }).distinctBy { it.key }
            val loaded = coroutineScope {
                wanted.map { f -> async { f.key to loadSnapshot(f) } }.awaitAll()
            }.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
            widgetLoadedAt = TimeSource.Monotonic.markNow()
            widgetSnapshots = widgetSnapshots + loaded
            publishWidget()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("widget", "load failed: $e")
        }
    }

    /** One favourite's rows, or null when they could not be loaded in time. */
    private suspend fun loadSnapshot(f: Favorite): WidgetSnapshot? = try {
        withTimeout(WIDGET_LOAD_TIMEOUT_MS) {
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
    } catch (e: TimeoutCancellationException) {
        Log.w("widget", "load timed out")
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("widget", "load failed: $e")
        null
    }

    // Main thread only.
    private val widgetMutex = Mutex()
    private var widgetLoadedAt: TimeSource.Monotonic.ValueTimeMark? = null
    /** The last rows loaded, by [Favorite.key]. */
    private var widgetSnapshots: Map<String, WidgetSnapshot> = emptyMap()
    /** Favourites that widgets on the home or lock screen are set to ([setWidgets]). */
    private var widgetKeys: Set<String> = emptySet()
    /** Some widget of postauto is on a screen: background refreshes keep it current. */
    private var widgetsShown = false

    /**
     * Swift reports the widgets on the home and lock screens (WidgetCenter): whether there are any, and the
     * favourites ([Favorite.key]) those set to one show. A newly chosen favourite is loaded right away. Main thread.
     */
    fun setWidgets(shown: Boolean, favoriteKeys: List<String>) {
        widgetsShown = shown
        val keys = favoriteKeys.toSet()
        if (keys == widgetKeys) return
        val added = keys - widgetKeys - widgetSnapshots.keys
        widgetKeys = keys
        if (added.isNotEmpty()) refreshWidget() else publishWidget()
    }

    /**
     * Main thread. Writes what the widgets show, if it changed: the automatic choice, the favourites widgets are set to,
     * and the favourites to choose from. Nothing before the automatic choice has been loaded once (the file keeps the
     * last run's data until then).
     */
    private fun publishWidget() {
        val favorites = graph.prefs.favorites.value
        val auto = widgetFavorite(favorites, graph.prefs.lastSearch)
        val autoSnapshot = if (auto == null) WidgetSnapshot.EMPTY else widgetSnapshots[auto.key] ?: return
        val chosen = favorites.filter { it.key in widgetKeys }.mapNotNull { f -> widgetSnapshots[f.key]?.let { f.key to it } }.toMap()
        val json = WidgetBundle(autoSnapshot, chosen, favorites).json()
        if (json == widgetWritten) return
        widgetWritten = json
        widgetSink?.invoke(json)
    }

    /**
     * The board on screen feeds the widgets (when it is a widget's favourite: a refresh there updates the widget too)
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
                val favorites = graph.prefs.favorites.value
                val shown = (listOfNotNull(widgetFavorite(favorites, graph.prefs.lastSearch)) + favorites.filter { it.key in widgetKeys })
                    .filter { it.from.id == from.id && it.to?.id == s.to?.id }
                if (shown.isEmpty()) return@collect
                // The board loaded with the favourite's own lines filter, so its rows serve each matching widget.
                widgetSnapshots = widgetSnapshots + shown.associate {
                    it.key to widgetSnapshot(it, s.departures, s.connections, source, fetchedAt, s.delaysAt, nowLocal())
                }
                publishWidget()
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
     * Seconds until the next background refresh should run, or -1 for none: in an hour for disruption alerts, in half
     * an hour while a widget is on a screen, sooner when a reminder rings within the next hour or two (20 minutes
     * before it, when live data is meaningful). iOS treats it as "not before" and decides itself.
     */
    fun backgroundRefreshDelay(): Long {
        val now = nowLocal()
        val hour = 60L * 60
        val reminder = graph.reminders.all().map { reminderTime(it) }.filter { it > now }.minOrNull()
            ?.let { maxOf(5L * 60, secondsUntil(Clock.System.now(), it) - 20L * 60) }
        val disruptions = if (graph.prefs.disruptionAlerts.value) hour else null
        val widgets = if (widgetsShown) 30L * 60 else null
        return listOfNotNull(reminder, disruptions, widgets).minOrNull() ?: -1
    }

    /**
     * The background app refresh: live times of reminders due soon (their notifications move with a delay), service
     * alerts, then the widgets' rows (the widget extension cannot fetch: without this they run out and ask to open
     * the app). Main thread. Never throws (except cancellation, when iOS ends the task).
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
        if (widgetsShown) loadWidgets(force = true)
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

    /**
     * Runs inside a background task, so leaving the app does not stop a download at once (iOS allows about 30 s
     * more). If it is stopped anyway, the next update resumes the partial download (Range, [TimetableStore.update]).
     */
    private suspend fun update(force: Boolean) = inBackgroundTask {
        try {
            graph.store.update(force)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("timetable", "update failed: $e")
        }
    }

    private suspend fun <T> inBackgroundTask(block: suspend () -> T): T {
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
            return block()
        } finally {
            end()
        }
    }

    private object Actions : AppActions {
        /** The user asked: any network, mobile data too. */
        override fun downloadTimetable() {
            scope.launch { update(force = true) }
        }

        override fun wifiOnlyChanged(wifiOnly: Boolean) = Unit

        override fun favoritesChanged() = refreshWidget()
    }
}
