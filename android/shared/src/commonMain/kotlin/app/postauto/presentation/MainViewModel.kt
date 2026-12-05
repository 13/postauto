package app.postauto.presentation

import app.postauto.core.*
import androidx.lifecycle.ViewModel
import app.postauto.data.AppGraph
import androidx.lifecycle.viewModelScope
import app.postauto.core.Connection
import app.postauto.core.Departure
import app.postauto.core.Leg
import app.postauto.core.LoadOutcome
import app.postauto.core.loadTwoPhase
import app.postauto.core.Mode
import app.postauto.core.Notice
import app.postauto.core.Source
import app.postauto.core.Station
import app.postauto.core.StopTime
import app.postauto.core.nowLocal
import app.postauto.core.Alert
import app.postauto.data.Board
import app.postauto.data.VehicleView
import app.postauto.data.Favorite
import app.postauto.data.Reminder
import app.postauto.data.NoDataException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import kotlin.time.Duration.Companion.seconds
import app.postauto.data.MAP_VEHICLE_CACHE

/** NEEDS_INTERNET: an address, POI or the current location is From or To, live data could not be had, and the timetable has no route (no stop within 1 km of it, or no timetable). */
enum class Problem { NO_DATA_OFFLINE, OUT_OF_RANGE, FAILED, NEEDS_INTERNET }

/** "Current location" in the stop picker: locating, or why it could not. */
enum class HereState { IDLE, LOCATING, NO_LOCATION, DENIED }

enum class PickTarget { FROM, TO }

sealed interface Screen {
    data object Home : Screen
    data class Picker(val target: PickTarget) : Screen
    data object Settings : Screen
    data object About : Screen
}

data class UiState(
    val from: Station? = null,
    val to: Station? = null,
    /** null = now (auto-refreshing). */
    val time: LocalDateTime? = null,
    /** [time] is the latest arrival, not the earliest departure; only with a chosen [time] and a destination. */
    val arriveBy: Boolean = false,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    /** "Earlier" is fetching the rows before the first shown one. */
    val loadingEarlier: Boolean = false,
    val departures: List<Departure> = emptyList(),
    val connections: List<Connection> = emptyList(),
    val source: Source? = null,
    val fetchedAt: LocalDateTime? = null,
    val problem: Problem? = null,
    /** Live data is being fetched while the timetable is shown. */
    val liveLoading: Boolean = false,
    /** The live data on screen could not be refreshed. */
    val stale: Boolean = false,
    /** Service notices that came with the live data. */
    val notices: List<Notice> = emptyList(),
    /** Time of the GTFS-RT delays applied to the timetable on screen (EFA failed); null = none applied. */
    val delaysAt: LocalDateTime? = null,
    /**
     * Line filter of a departure board ([lineKey]s), empty = all. Applied on display only: [departures] keeps every
     * row, so paging and refreshes work as without a filter. Saved with the favourite when the board is one.
     */
    val lines: Set<String> = emptySet(),
    /**
     * Which of the loaded rows are shown ([departures] after the filter, or [connections]): a new board shows
     * [INITIAL_ROWS], each "Earlier"/"Later" [STEP_ROWS] more. A silent refresh keeps the count.
     */
    val window: RowWindow = RowWindow(),
    /**
     * Walking From → To, shown as the first row above [connections] when it is short enough (see [Walk]); null for a
     * departure board, a long walk, or ends without a known position. [connections] then holds only the ones that beat it.
     */
    val walk: Walk? = null,
) {
    /** The departure rows to show: [departures] filtered by [lines], within [window]. */
    val shownDepartures: List<Departure> get() = windowed(filterDepartures(departures, lines), { it.planned }, window)

    /** The connection rows to show: [connections] within [window]. */
    val shownConnections: List<Connection> get() = windowed(connections, { it.departure.planned }, window)

    /** Day headers of [shownDepartures] (index → day), when they span several days; see [dayHeaders]. */
    val departureDayHeaders: Map<Int, LocalDate> get() = dayHeaders(shownDepartures) { it.planned }

    /** Day headers of [shownConnections], as [departureDayHeaders]. */
    val connectionDayHeaders: Map<Int, LocalDate> get() = dayHeaders(shownConnections) { it.departure.planned }

    /** Only the walk is worth it: every connection loaded was slower (the UI says "Walking is quicker than any bus"). */
    val walkOnly: Boolean get() = to != null && walk != null && connections.isEmpty() && !loading

    /** An "arrive by" search (only with a chosen time and a destination). */
    private val byArrival: Boolean get() = arriveBy && time != null && to != null

    /**
     * "Later" can show more: always, except next to a [walk] when departing: rows after the loaded ones leave later
     * still and so cannot beat walking; then only the loaded rows not yet shown.
     */
    val canLoadLater: Boolean
        get() = to == null || walk == null || byArrival || hiddenAfter(connections, { it.departure.planned }, window) > 0

    /** "Earlier" can show more: as [canLoadLater], for an "arrive by" search next to a [walk] (earlier rows leave earlier). */
    val canLoadEarlier: Boolean
        get() = to == null || walk == null || !byArrival || hiddenBefore(connections, { it.departure.planned }, window) > 0

    /** The ⚠ of a departure row: a notice attached to its line applies at its time. */
    fun departureNotice(d: Departure): Boolean = noticeMarks(notices, d.line, d.planned)

    /** The ⚠ of a connection row: on any of its rides. */
    fun connectionNotice(c: Connection): Boolean = c.legs.any { it.mode != Mode.WALK && noticeMarks(notices, it.line, it.from.depPlanned ?: it.from.arrPlanned) }

    /**
     * The notices for the banner: those that apply during the rows shown (from the first to the last planned time);
     * without rows, those that apply at the board's time.
     */
    val shownNotices: List<Notice>
        get() {
            // Only the walk is shown: notices about the buses left out would be noise.
            if (notices.isEmpty() || walkOnly) return emptyList()
            val times = if (to == null) shownDepartures.map { it.planned } else shownConnections.flatMap { c -> c.legs.mapNotNull { it.from.depPlanned ?: it.from.arrPlanned } }
            val from = times.minOrNull() ?: time ?: fetchedAt ?: return notices
            val until = times.maxOrNull() ?: from
            return notices.filter { it.activeDuring(from, until) }
        }

    /** The filter chips of a departure board; none for connections. */
    val lineChips: List<LineChip> get() = if (to == null) app.postauto.presentation.lineChips(departures, lines) else emptyList()

    /** From is a place, which has no departure board: nothing loads until a destination is chosen (the UI says so). */
    val needsDestination: Boolean get() = from?.isPlace == true && to == null

    /** Connections with a place at either end come from EFA only. */
    val hasPlace: Boolean get() = from?.isPlace == true || to?.isPlace == true

    /** The current location cannot be a favourite (the UI hides the star). */
    val canFavorite: Boolean get() = from != null && from.kind != PlaceKind.LOCATION && to?.kind != PlaceKind.LOCATION
}

/**
 * What the details sheet shows. [vehicles]: where the vehicle of a ride leg is now, by index into [legs]. [paths]: a
 * ride leg's way along the streets fetched for the map ([MainViewModel.mapOpened]), by the same index.
 * [lineVehicles]: every vehicle now on the ride's lines, only while the map is open and online (else null).
 * [runs]: each ride leg's whole timetable run with its live times and street geometry (see [RideRun]), by the same
 * index: the map's way when EFA has none (offline), and the place of a bus without GPS.
 */
data class Details(
    val title: Leg?,
    val departure: Departure?,
    val legs: List<Pair<Leg, List<StopTime>>>,
    val loading: Boolean,
    val vehicles: Map<Int, VehicleView> = emptyMap(),
    val paths: Map<Int, List<Pair<Double, Double>>> = emptyMap(),
    val lineVehicles: List<LineVehicles>? = null,
    /** When the last vehicle poll answered (device clock): the map's ages tick on from it. */
    val polledAt: LocalDateTime? = null,
    /** Heading of each vehicle's last move between polls, by vehicle key (see [HeadingTracker]). */
    val moved: Map<String, Double> = emptyMap(),
    val runs: Map<Int, RideRun> = emptyMap(),
    /** The details of the walk row ([MainViewModel.showWalk]): its one leg is this walk (approximate when estimated). */
    val walk: Walk? = null,
)

/**
 * When the ride's bus can be seen: from [EARLIEST_VEHICLE] before its first planned departure to [LATEST_VEHICLE] after
 * its last planned arrival (the bounds [vehicleOn] accepts a position within; outside them no position fits the trip).
 * Taken over the legs and their stops; null when no time is known (then there is no window to poll within).
 */
internal fun pollWindow(d: Details): OpenEndRange<LocalDateTime>? {
    val legs = d.legs.map { it.first }.ifEmpty { listOfNotNull(d.title) }
    val stops = d.legs.flatMap { it.second }
    val times = legs.flatMap { listOf(it.from.depPlanned, it.to.arrPlanned) } + stops.flatMap { listOf(it.arrPlanned, it.depPlanned) }
    val known = times.filterNotNull()
    val first = known.minOrNull() ?: return null
    val last = known.max()
    return first.minusMinutes(EARLIEST_VEHICLE.inWholeMinutes)..<last.plusMinutes(LATEST_VEHICLE.inWholeMinutes)
}

class MainViewModel(
    graph: AppGraph,
    private val actions: AppActions,
    /** The wall clock the vehicle poll measures a ride's window against; tests set it. */
    private val clock: () -> LocalDateTime = ::nowLocal,
) : ViewModel() {
    val repo = graph.repository
    val prefs = graph.prefs
    private val reminderStore = graph.reminders
    val reminders = reminderStore.active
    val remindersAvailable: Boolean get() = reminderStore.available

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _screen = MutableStateFlow<Screen>(Screen.Home)
    val screen: StateFlow<Screen> = _screen.asStateFlow()

    private val _details = MutableStateFlow<Details?>(null)
    val details: StateFlow<Details?> = _details.asStateFlow()

    /** Ticks every 15 s so countdowns stay current. */
    private val _now = MutableStateFlow(nowLocal())
    val now: StateFlow<LocalDateTime> = _now.asStateFlow()

    val favorites = prefs.favorites
    val recents = prefs.recents
    val dataStatus = repo.store.status
    val dataProgress = repo.store.progress
    val dataError = repo.store.lastError
    val dataInterrupted = repo.store.interrupted
    val wifiOnly = prefs.wifiOnly
    val scheduledUpdates get() = actions.scheduledUpdates
    val theme = prefs.theme
    val dynamicColor = prefs.dynamicColor
    val stopNames = prefs.stopNames
    val reminderLead = prefs.reminderLead
    val disruptionAlerts = prefs.disruptionAlerts

    /** Notices swiped away on the board (see [dismissNotices]); the banner shows [undismissed] ones only. */
    val dismissedNotices = prefs.dismissedNotices

    private var loadJob: Job? = null
    private var loadGeneration = 0
    private var loadMoreJob: Job? = null
    private var loadEarlierJob: Job? = null

    /** The user paged back with "Earlier": a silent refresh then keeps the rows before its first one. */
    private var earlierLoaded = false

    /** Loads the stops of the open details and polls its vehicles; replaced by each new details request. */
    private var detailsJob: Job? = null

    /** Fetches the way of the open departure for its map ([mapOpened]). */
    private var pathJob: Job? = null

    /** See [setVisible]; true until the UI says otherwise. */
    private val visible = MutableStateFlow(true)

    /** The map of the open details is on screen ([mapOpened], [mapClosed]): the poll then also fetches the line's vehicles. */
    private val mapOpen = MutableStateFlow(false)

    init {
        prefs.lastSearch?.let { _state.value = UiState(from = it.from, to = it.to, lines = it.lines) }
        // Dismissed notices that have expired are forgotten.
        prefs.dismissedNotices.value.let { d -> pruneDismissed(d, nowLocal()).let { if (it != d) prefs.setDismissedNotices(it) } }
        viewModelScope.launch {
            while (isActive) {
                _now.value = nowLocal()
                delay(15_000)
            }
        }
        // Reload once the offline timetable becomes available (first download finished).
        viewModelScope.launch {
            var wasReady = false
            repo.store.status.collect { s ->
                val ready = s is app.postauto.data.TimetableStore.Status.Ready
                if (ready && !wasReady && (_state.value.problem != null || _state.value.source == null)) load()
                wasReady = ready
            }
        }
        load()
    }

    // ---------------------------------------------------------------- navigation
    fun open(screen: Screen) {
        // A failed "Current location" from an earlier visit is not shown again; tapping retries anyway.
        if (screen is Screen.Picker && _here.value != HereState.LOCATING) _here.value = HereState.IDLE
        _screen.value = screen
    }

    fun back(): Boolean {
        _screen.value = when (_screen.value) {
            Screen.Home -> return false
            Screen.About -> Screen.Settings
            else -> Screen.Home
        }
        return true
    }

    // ---------------------------------------------------------------- search inputs
    private val _nearby = MutableStateFlow<NearbyState>(NearbyState.Idle)
    val nearby: StateFlow<NearbyState> = _nearby.asStateFlow()

    /**
     * The UI starts getting a position (permission granted). Returns false while a lookup is already running, so a
     * second tap does nothing; the UI then calls [locate] with the fix or [locationUnavailable] without one.
     */
    fun locationRequested(): Boolean {
        if (_nearby.value == NearbyState.Locating) return false
        _nearby.value = NearbyState.Locating
        return true
    }

    /** Stops near [lat]/[lon]; with [pickFor], directly uses the nearest one. */
    fun locate(lat: Double, lon: Double, pickFor: PickTarget? = null) {
        _nearby.value = NearbyState.Locating
        viewModelScope.launch {
            val stops = try {
                repo.nearby(lat, lon)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null // unreadable timetable: same as none
            }
            val result = when {
                stops == null -> NearbyState.Failed(NearbyState.Reason.NO_TIMETABLE)
                stops.isEmpty() -> NearbyState.Failed(NearbyState.Reason.NONE_CLOSE)
                else -> NearbyState.Found(stops)
            }
            if (result is NearbyState.Found) nearbyFoundAt.value = nowLocal()
            _nearby.value = result
            // Only from the screen that asked (home): a late fix must not pull the user out of a picker.
            if (pickFor != null && result is NearbyState.Found && _screen.value == Screen.Home) pick(pickFor, result.stops.first().first)
        }
    }

    /**
     * For Kotlin UIs: gets a position with [fix] (lat to lon, null = none) in the view model's scope, so leaving the
     * screen that asked does not abandon the lookup and leave "Locating…" behind. Ignored while one is running.
     */
    fun locateWith(pickFor: PickTarget?, fix: suspend () -> Pair<Double, Double>?) {
        if (!locationRequested()) return
        viewModelScope.launch {
            val p = try {
                fix()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null // a failing location service is "no position"
            }
            if (p == null) locationUnavailable() else locate(p.first, p.second, pickFor)
        }
    }

    /** No position could be obtained. */
    fun locationUnavailable() {
        _nearby.value = NearbyState.Failed(NearbyState.Reason.NO_LOCATION)
    }

    fun locationDenied() {
        _nearby.value = NearbyState.Failed(NearbyState.Reason.DENIED)
    }

    private val _here = MutableStateFlow(HereState.IDLE)
    val here: StateFlow<HereState> = _here.asStateFlow()

    /** When the stops in [nearby] were found (the position's time). */
    private val nearbyFoundAt = MutableStateFlow<LocalDateTime?>(null)

    /** Estimated minutes on foot to the From stop, while a recent position is known (see [walkToFrom]); else null. */
    val walkToFrom: StateFlow<Int?> = combine(_state, _nearby, nearbyFoundAt, _now) { s, n, at, now -> app.postauto.presentation.walkToFrom(s.from, n, at, now) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** "Current location" tapped and permission granted: false while a lookup is already running (like [locationRequested]). */
    fun hereRequested(): Boolean {
        if (_here.value == HereState.LOCATING) return false
        _here.value = HereState.LOCATING
        return true
    }

    /**
     * The position for "Current location", picked as [target] under [name] (the UI's localized label). Only while that
     * picker is still open: a late fix must not change the search after the user went elsewhere.
     */
    fun hereFound(target: PickTarget, lat: Double, lon: Double, name: String) {
        _here.value = HereState.IDLE
        if (_screen.value == Screen.Picker(target)) pick(target, Station.here(lat, lon, name))
    }

    fun hereUnavailable() {
        _here.value = HereState.NO_LOCATION
    }

    fun hereDenied() {
        _here.value = HereState.DENIED
    }

    /** For Kotlin UIs: [fix] in the view model's scope, then [hereFound] or [hereUnavailable]. Ignored while one runs. */
    fun pickHereWith(target: PickTarget, name: String, fix: suspend () -> Pair<Double, Double>?) {
        if (!hereRequested()) return
        viewModelScope.launch {
            val p = try {
                fix()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (p == null) hereUnavailable() else hereFound(target, p.first, p.second, name)
        }
    }

    fun pick(target: PickTarget, station: Station) {
        prefs.addRecent(station)
        _state.update {
            when (target) {
                PickTarget.FROM -> if (it.to?.id == station.id) it.copy(from = station, to = it.from) else it.copy(from = station)
                PickTarget.TO -> if (it.from?.id == station.id) it.copy(to = station, from = it.to) else it.copy(to = station)
            }.withLinesFrom(it)
        }
        _screen.value = Screen.Home
        searchChanged()
    }

    fun swap() {
        _state.update { if (it.to == null) it else it.copy(from = it.to, to = it.from).withLinesFrom(it) }
        searchChanged()
    }

    fun clearTo() {
        _state.update { it.copy(to = null).withLinesFrom(it) }
        searchChanged()
    }

    /**
     * The line filter after from/to changed from [before]: a favourite's own filter; otherwise the filter stays
     * while the stop stays (e.g. a destination set and cleared again), and a new stop starts unfiltered.
     */
    private fun UiState.withLinesFrom(before: UiState): UiState = copy(
        lines = prefs.favorite(from, to)?.lines ?: if (from?.id == before.from?.id) before.lines else emptySet(),
    )

    /**
     * [t] is cut to whole minutes: pickers may carry seconds, and "07:05:37" would skip the 07:05 bus. [arriveBy]
     * only applies to a chosen time with a destination ("now" always means leaving now).
     */
    fun setTime(t: LocalDateTime?, arriveBy: Boolean = false) {
        _state.update { it.copy(time = t?.truncatedToMinutes(), arriveBy = arriveBy) }
        searchChanged()
    }

    fun openFavorite(f: Favorite) {
        _state.update { it.copy(from = f.from, to = f.to, lines = f.lines) }
        searchChanged()
    }

    /** A new favourite keeps the board's line filter (connections are not filtered). */
    fun toggleFavorite() {
        val s = _state.value
        if (!s.canFavorite) return
        s.from?.let { prefs.toggleFavorite(it, s.to, if (s.to == null) s.lines else emptySet()) }
        refreshWidgets()
    }

    /** Selects or unselects one line chip ([LineChip.key]). */
    fun toggleLine(key: String) = setLines(_state.value.lines.let { if (key in it) it - key else it + key })

    /** "All lines". */
    fun clearLines() = setLines(emptySet())

    /** No reload: the filter only changes which loaded rows are shown. Saved with the favourite or the last search. */
    private fun setLines(lines: Set<String>) {
        val s = _state.updateAndGet { it.copy(lines = lines) }
        val from = s.from ?: return
        prefs.lastSearch = Favorite(from, s.to, lines)
        if (prefs.isFavorite(from, s.to)) {
            prefs.setFavoriteLines(from, s.to, lines)
            refreshWidgets()
        } else if (prefs.favorites.value.none { it.fitsWidget }) {
            refreshWidgets() // the widget shows the last search
        }
    }

    fun removeFavorite(f: Favorite) {
        prefs.removeFavorite(f)
        refreshWidgets()
    }

    /** See [Prefs.moveFavorite]. */
    fun moveFavorite(from: Int, to: Int) {
        val before = prefs.favorites.value
        prefs.moveFavorite(from, to)
        if (prefs.favorites.value != before) refreshWidgets()
    }

    /**
     * Opens the saved favourite from → to on the home screen (a shortcut or notification was tapped). False if there
     * is no such favourite (any more); the caller may then resolve the stops another way.
     */
    fun openFavoriteByIds(fromId: String, toId: String?): Boolean {
        val f = prefs.favoriteByIds(fromId, toId) ?: return false
        hideDetails()
        _screen.value = Screen.Home
        openFavorite(f)
        return true
    }

    /**
     * A board handed over by a widget, a notification or a link. The ids are untrusted: a saved favourite with them
     * opens (places included), else stops are looked up once the index is ready; an unknown From opens nothing.
     */
    fun openBoardByIds(fromId: String, toId: String?) {
        if (openFavoriteByIds(fromId, toId)) return
        viewModelScope.launch {
            repo.awaitReady()
            val from = repo.station(fromId) ?: return@launch
            hideDetails()
            _screen.value = Screen.Home
            openFavorite(Favorite(from, toId?.let(repo::station)))
        }
    }

    /** The widget shows the first favourite (or the last search), so it follows these changes. */
    private fun refreshWidgets() = actions.favoritesChanged()

    private fun searchChanged() {
        val s = _state.value
        prefs.lastSearch = s.from?.let { Favorite(it, s.to, s.lines) }
        if (prefs.favorites.value.none { it.fitsWidget }) refreshWidgets() // the widget shows the last search
        _state.update {
            it.copy(
                arriveBy = it.arriveBy && it.time != null && it.to != null, // e.g. the destination was cleared
                departures = emptyList(), connections = emptyList(), source = null, problem = null, stale = false, notices = emptyList(), delaysAt = null,
                window = RowWindow(), walk = null,
            )
        }
        load()
    }

    /** Hides [notices] from the board's banner until they change or expire; the rows keep their marks. */
    fun dismissNotices(notices: List<Notice>) {
        if (notices.isNotEmpty()) prefs.setDismissedNotices(app.postauto.presentation.dismissNotices(prefs.dismissedNotices.value, notices, nowLocal()))
    }

    /** Undo of [dismissNotices]. */
    fun undismissNotices(notices: List<Notice>) = prefs.setDismissedNotices(app.postauto.presentation.undismissNotices(prefs.dismissedNotices.value, notices))

    /** Stops for the picker; the user's favourite and recent stops go first among equally good matches. */
    suspend fun search(q: String): List<Station> {
        val preferred = HashSet<String>()
        prefs.favorites.value.forEach { f -> preferred += f.from.id; f.to?.let { preferred += it.id } }
        prefs.recents.value.forEach { preferred += it.id }
        return repo.search(q, preferred)
    }

    /** Addresses and POIs (EFA, online only) for the picker's second section; empty on any problem. */
    suspend fun searchPlaces(q: String): List<Station> = repo.searchPlaces(q)

    /** A stop-level service alert active now for this station (stop picker rows). */
    fun stationAlert(id: String): Alert? = repo.stationAlert(id)

    // ---------------------------------------------------------------- loading
    fun refresh() = load(silent = false)

    /** Background refresh while the screen is visible and showing "now". */
    fun autoRefresh() {
        val s = _state.value
        if (s.time == null && s.from != null && !s.needsDestination && !s.loading && !s.loadingMore && !s.loadingEarlier) load(silent = true)
    }

    private fun departureKey(d: Departure): Any = d.planned to d.line + d.destination
    private fun connectionKey(c: Connection): Any = c.departure.planned to c.arrival.planned

    /** [first] followed by those of [then] not already in it (same keys for load more, earlier and silent refresh). */
    private fun <T> merge(first: List<T>, then: List<T>, key: (T) -> Any): List<T> {
        val seen = first.mapTo(HashSet(), key)
        return first + then.filter { key(it) !in seen }
    }

    /** [earlier] rows not already shown, then the [shown] rows unchanged. */
    private fun <T> prepend(earlier: List<T>, shown: List<T>, key: (T) -> Any): List<T> {
        val seen = shown.mapTo(HashSet(), key)
        return earlier.filter { key(it) !in seen } + shown
    }

    /**
     * A silent refresh must not shrink a board the user paged through: the new first page, then the earlier rows
     * planned after its last row; after "Earlier", the rows planned before its first row stay in front.
     * Returns the list now on screen.
     */
    private fun <T> keepPaged(b: Board<T>, silent: Boolean, onScreen: UiState, rows: List<T>, planned: (T) -> LocalDateTime?, key: (T) -> Any): List<T> {
        if (!silent || onScreen.source != b.source) return b.items
        var shown = b.items
        val last = b.items.lastOrNull()?.let(planned)
        if (last != null && rows.size > b.items.size) shown = merge(shown, rows.filter { r -> planned(r).let { p -> p != null && p > last } }, key)
        val first = b.items.mapNotNull(planned).minOrNull()
        if (earlierLoaded && first != null) shown = prepend(rows.filter { r -> planned(r).let { p -> p != null && p < first } }, shown, key)
        return shown
    }

    /**
     * The window for a newly published board: a new search or pull-to-refresh starts at [INITIAL_ROWS]; a silent
     * refresh keeps the user's count, starting at the new board's first row (departed ones dropped off), or where it
     * was when "Earlier" rows are kept in front.
     */
    private fun <T> windowFor(b: Board<T>, silent: Boolean, onScreen: UiState, planned: (T) -> LocalDateTime?): RowWindow {
        val anchor = anchorOf(b.items, planned)
        return when {
            !silent -> RowWindow(anchor)
            earlierLoaded && onScreen.source == b.source -> onScreen.window
            else -> onScreen.window.copy(anchor = anchor, before = 0)
        }
    }

    private fun publishDepartures(b: Board<Departure>, silent: Boolean = false): List<Departure> {
        var shown = b.items
        _state.update {
            shown = keepPaged(b, silent, it, it.departures, { d -> d.planned }, ::departureKey)
            it.copy(
                departures = shown, connections = emptyList(), source = b.source, fetchedAt = b.fetchedAt, problem = null, stale = false, notices = b.notices, delaysAt = b.delaysAt,
                window = windowFor(b, silent, it) { d -> d.planned }, walk = null,
            )
        }
        return shown
    }

    /**
     * The estimated walk From → To of the newest load ([estimateWalk]); EFA's own walk replaces it when the live answer
     * has one.
     */
    private var walkEstimate: Walk? = null

    /** The estimated walk between [from] and [to] by their positions (places carry theirs, stops from the timetable). */
    private suspend fun estimateWalk(from: Station, to: Station): Walk? = quietly("walk estimate") {
        val a = repo.position(from) ?: return@quietly null
        val b = repo.position(to) ?: return@quietly null
        estimatedWalk(from.name, a.first, a.second, to.name, b.first, b.second)
    }

    /**
     * Publishes connections: the walk (see [walkFor]) above the rows that beat it ([connectionRows]); also rows kept
     * from before by a silent refresh are checked against it, as time has moved on.
     */
    private fun publishConnections(b: Board<Connection>, silent: Boolean = false): List<Connection> {
        var shown = b.items
        _state.update {
            val byArrival = it.arriveBy && it.time != null
            val walk = walkFor(b.items, walkEstimate, it.time ?: b.fetchedAt, byArrival)
            val board = b.copy(items = connectionRows(b.items, walk, byArrival))
            shown = connectionRows(keepPaged(board, silent, it, it.connections, { c -> c.departure.planned }, ::connectionKey), walk, byArrival)
            it.copy(
                connections = shown, departures = emptyList(), source = b.source, fetchedAt = b.fetchedAt, problem = null, stale = false, notices = b.notices, delaysAt = b.delaysAt,
                window = windowFor(board, silent, it) { c -> c.departure.planned }, walk = walk,
            )
        }
        return shown
    }

    /** Rows of a further page ("Earlier", "Later") as [publishConnections] keeps them, next to the walk on screen. */
    private fun pageRows(more: List<Connection>, st: UiState): List<Connection> =
        connectionRows(more, st.walk, st.arriveBy && st.time != null)

    /** The loaded rows the window works on: departures after the line filter, or connections. */
    private fun windowRows(s: UiState): List<Any> = if (s.to == null) filterDepartures(s.departures, s.lines) else s.connections

    private fun plannedOf(row: Any): LocalDateTime? = when (row) {
        is Departure -> row.planned
        is Connection -> row.departure.planned
        else -> null
    }

    /**
     * Two phases: (1) the on-device timetable, shown instantly; (2) live data, swapped in when it arrives.
     * A weak signal therefore never means waiting for a spinner. If live data fails, the timetable stays, or
     * the last live result stays and is marked as not current. When EFA failed (threw, not "answered empty") and the
     * timetable is shown, GTFS-RT delays are applied to it afterwards, as a second publish.
     */
    private fun load(silent: Boolean = false) {
        refreshAlerts()
        val s = _state.value
        val from = s.from ?: return
        val to = s.to
        loadJob?.cancel()
        loadMoreJob?.cancel()
        loadEarlierJob?.cancel()
        if (!silent) earlierLoaded = false
        _state.update { it.copy(loadingMore = false, loadingEarlier = false) }
        val generation = ++loadGeneration
        if (s.needsDestination) {
            _state.update { it.copy(loading = false, liveLoading = false) }
            return
        }
        loadJob = viewModelScope.launch {
            if (!silent) _state.update { it.copy(loading = true) }
            try {
                repo.awaitReady()
                walkEstimate = if (to != null) estimateWalk(from, to) else null
                val liveOnScreen = _state.value.source == Source.LIVE
                var efaFailed = false
                suspend fun <T> efa(block: suspend () -> T): T = try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    efaFailed = true
                    throw e
                }
                // The last board published by this load, i.e. the one on screen when it ends.
                var shownDepartures: List<Departure>? = null
                var shownConnections: List<Connection>? = null
                val outcome = if (to != null && s.hasPlace) {
                    // The timetable walks to and from the place's nearest stops, shown at once; EFA replaces it. Without
                    // a stop nearby (or a position) the timetable phase fails, so offline that ends in NEEDS_INTERNET.
                    loadTwoPhase(
                        liveOnScreen, repo.isOnline(),
                        offline = { repo.offlinePlaceConnections(from, to, s.time, s.arriveBy) },
                        live = { repo.liveConnections(from.id, to.id, s.time, s.arriveBy) },
                        publish = { shownConnections = publishConnections(it, silent) },
                        liveStarted = { _state.update { it.copy(liveLoading = true) } },
                        isEmpty = { it.items.isEmpty() },
                    )
                } else if (to == null) {
                    loadTwoPhase(
                        liveOnScreen, repo.isOnline(),
                        // "Now": delays downloaded by a recent refresh are applied at once (no download), so they don't flicker away.
                        offline = { if (s.time == null) repo.backupDepartures(from.id, null, cachedOnly = true) else repo.offlineDepartures(from.id, s.time) },
                        live = { efa { repo.liveDepartures(from.id, s.time) } },
                        publish = { shownDepartures = publishDepartures(it, silent) },
                        liveStarted = { _state.update { it.copy(liveLoading = true) } },
                        isEmpty = { it.items.isEmpty() },
                    )
                } else {
                    loadTwoPhase(
                        liveOnScreen, repo.isOnline(),
                        offline = { if (s.time == null) repo.backupConnections(from.id, to.id, null, cachedOnly = true) else repo.offlineConnections(from.id, to.id, s.time, s.arriveBy) },
                        live = { efa { repo.liveConnections(from.id, to.id, s.time, s.arriveBy) } },
                        publish = { shownConnections = publishConnections(it, silent) },
                        liveStarted = { _state.update { it.copy(liveLoading = true) } },
                        isEmpty = { it.items.isEmpty() },
                    )
                }
                if (outcome == LoadOutcome.Offline && efaFailed) quietly("backup delays") {
                    // Only onto the same board, still on screen, of the newest load (load more may have added rows).
                    shownDepartures?.let { b ->
                        val delayed = repo.backupDepartures(from.id, s.time)
                        if (delayed.delaysAt != null && generation == loadGeneration && _state.value.departures === b) publishDepartures(delayed, silent)
                    }
                    if (to != null) shownConnections?.let { b ->
                        val delayed = repo.backupConnections(from.id, to.id, s.time, s.arriveBy)
                        if (delayed.delaysAt != null && generation == loadGeneration && _state.value.connections === b) publishConnections(delayed, silent)
                    }
                }
                when (outcome) {
                    LoadOutcome.Live, LoadOutcome.Offline -> Unit
                    LoadOutcome.StaleLive -> _state.update { it.copy(stale = true) }
                    is LoadOutcome.Failed -> _state.update {
                        it.copy(
                            problem = when (outcome.offlineError) {
                                is NoDataException.Offline -> Problem.NO_DATA_OFFLINE
                                is NoDataException.OutOfRange -> Problem.OUT_OF_RANGE
                                is NoDataException.NeedsInternet -> Problem.NEEDS_INTERNET
                                else -> Problem.FAILED
                            },
                        )
                    }
                }
            } finally {
                // A superseded (cancelled) load must not touch the indicators of the newer one.
                if (generation == loadGeneration) _state.update { it.copy(loading = false, liveLoading = false) }
            }
        }
    }

    /** Fire-and-forget: the stored service alerts are fetched when older than an hour; never awaited by a board. */
    private fun refreshAlerts() {
        viewModelScope.launch {
            try {
                repo.refreshAlerts()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // never throws by contract; a broken alert fetch must not take the app down
            }
        }
    }

    /**
     * "Later": shows [STEP_ROWS] more rows, all of one day (fewer when that day has fewer left; see [revealAfter]).
     * They come from the rows already loaded while there are enough (after the line filter, see [laterReady]);
     * otherwise pages after the last loaded one are fetched first, up to [MAX_FETCHES], until there are.
     */
    fun loadMore() {
        val s = _state.value
        val from = s.from ?: return
        if (s.loadingMore || s.loading) return
        if (s.departures.isEmpty() && s.connections.isEmpty()) return
        if (!s.canLoadLater) return
        if (laterReady(windowRows(s), ::plannedOf, s.window)) {
            _state.update { it.copy(window = revealAfter(windowRows(it), ::plannedOf, it.window)) }
            return
        }
        val gen = loadGeneration
        // The page belongs to the board it was requested for; a newer search makes it stale.
        fun current(st: UiState) = gen == loadGeneration && st.from?.id == from.id && st.source == s.source
        loadMoreJob = viewModelScope.launch {
            _state.update { it.copy(loadingMore = true) }
            try {
                quietly("load more") {
                    repeat(MAX_FETCHES) {
                        val st = _state.value
                        if (!current(st) || laterReady(windowRows(st), ::plannedOf, st.window)) return@quietly
                        val last = (if (s.to == null) st.departures.maxOfOrNull { it.planned } else st.connections.mapNotNull { it.departure.planned }.maxOrNull()) ?: return@quietly
                        val after = last.plusMinutes(1)
                        val added = if (s.to == null) {
                            val more = (if (s.source == Source.OFFLINE) repo.offlineDepartures(from.id, after) else repo.departures(from.id, after)).items
                            val before = _state.value.departures.size
                            _state.updateAndGet { x -> if (!current(x)) x else x.copy(departures = merge(x.departures, more, ::departureKey)) }.departures.size - before
                        } else {
                            val more = pageRows((if (s.source == Source.OFFLINE) repo.offlineConnections(from.id, s.to.id, after) else repo.connections(from.id, s.to.id, after, liveOnly = s.hasPlace)).items, st)
                            val before = _state.value.connections.size
                            _state.updateAndGet { x -> if (!current(x)) x else x.copy(connections = merge(x.connections, more, ::connectionKey)) }.connections.size - before
                        }
                        if (added <= 0) return@quietly // the end of the service
                    }
                }
            } finally {
                if (gen == loadGeneration) {
                    _state.update { st -> if (!current(st)) st.copy(loadingMore = false) else st.copy(loadingMore = false, window = revealAfter(windowRows(st), ::plannedOf, st.window)) }
                }
            }
        }
    }

    /**
     * "Earlier": shows [STEP_ROWS] more rows before the first shown one, all of one day: first the earlier ones of the
     * day shown, then the last ones of the day before (counterpart of [loadMore], same source and guards), from the
     * loaded ones while there are enough ([earlierReady]). Otherwise fetched first: departures, the page before the
     * earliest loaded one; connections, also for arrive-by, the latest ones arriving by the earliest loaded arrival
     * that leave before the earliest loaded departure (one leaving earlier and arriving later would be no use).
     */
    fun loadEarlier() {
        val s = _state.value
        val from = s.from ?: return
        if (s.loadingEarlier || s.loading) return
        if (s.departures.isEmpty() && s.connections.isEmpty()) return
        if (!s.canLoadEarlier) return
        if (earlierReady(windowRows(s), ::plannedOf, s.window)) {
            _state.update { it.copy(window = revealBefore(windowRows(it), ::plannedOf, it.window)) }
            return
        }
        val offline = s.source == Source.OFFLINE
        val gen = loadGeneration
        fun current(st: UiState) = gen == loadGeneration && st.from?.id == from.id && st.source == s.source
        loadEarlierJob = viewModelScope.launch {
            _state.update { it.copy(loadingEarlier = true) }
            try {
                quietly("load earlier") {
                    repeat(MAX_FETCHES) {
                        val st = _state.value
                        if (!current(st) || earlierReady(windowRows(st), ::plannedOf, st.window)) return@quietly
                        val added = if (s.to == null) {
                            val first = st.departures.minOfOrNull { it.planned } ?: return@quietly
                            val more = rowsBefore(first, DEPARTURE_PAGE, { it.planned }) { t ->
                                (if (offline) repo.offlineDepartures(from.id, t, DEPARTURE_PAGE) else repo.departures(from.id, t, DEPARTURE_PAGE)).items
                            }
                            val before = st.departures.size
                            _state.updateAndGet { x -> if (!current(x)) x else x.copy(departures = prepend(more, x.departures, ::departureKey)) }.departures.size - before
                        } else {
                            val first = st.connections.mapNotNull { it.departure.planned }.minOrNull() ?: return@quietly
                            val by = st.connections.mapNotNull { it.arrival.planned }.minOrNull() ?: return@quietly
                            val board = if (offline) repo.offlineConnections(from.id, s.to.id, by, arriveBy = true) else repo.connections(from.id, s.to.id, by, arriveBy = true, liveOnly = s.hasPlace)
                            val more = pageRows(board.items, st).filter { c -> c.departure.planned.let { it != null && it < first } }
                            val before = st.connections.size
                            _state.updateAndGet { x -> if (!current(x)) x else x.copy(connections = prepend(more, x.connections, ::connectionKey)) }.connections.size - before
                        }
                        if (gen == loadGeneration && added > 0) earlierLoaded = true
                        if (added <= 0) return@quietly // nothing earlier (start of the day's service)
                    }
                }
            } finally {
                if (gen == loadGeneration) {
                    _state.update { st -> if (!current(st)) st.copy(loadingEarlier = false) else st.copy(loadingEarlier = false, window = revealBefore(windowRows(st), ::plannedOf, st.window)) }
                }
            }
        }
    }

    // ---------------------------------------------------------------- details
    fun showDetails(d: Departure) {
        val leg = Leg(d.line, d.mode, d.destination, StopTime(d.stationId, _state.value.from?.name.orEmpty(), null, null, d.planned, d.estimated), StopTime(null, d.destination, null, null, null, null), wheelchair = d.wheelchair, bikes = d.bikes, strike = d.strike)
        openDetails(
            Details(leg, d, emptyList(), loading = true),
            stops = { listOf(leg to repo.stopsOf(d)) },
            rides = mapOf(0 to leg),
            vehicle = { _, maxAge -> repo.vehicleFor(d, maxAge) },
        )
    }

    fun showDetails(c: Connection) {
        openDetails(
            Details(null, null, c.legs.map { it to it.stops }, loading = true),
            stops = { c.legs.map { it to repo.stopsOf(it) } },
            rides = c.legs.withIndex().filter { it.value.mode != Mode.WALK }.associate { it.index to it.value },
            vehicle = { i, maxAge -> repo.vehicleFor(c.legs[i], maxAge) },
        )
    }

    /**
     * The walk row was tapped: its details as a one-leg connection, with EFA's way or a straight line on the map.
     * Nothing to poll (no vehicle) and no reminder.
     */
    fun showWalk() {
        val w = _state.value.walk ?: return
        val legs = w.asConnection().legs.map { it to emptyList<StopTime>() }
        openDetails(Details(null, null, legs, loading = true, walk = w), stops = { legs }, rides = emptyMap(), vehicle = { _, _ -> null })
    }

    /** Best-effort work: logs and returns null on failure instead of crashing the scope. */
    private suspend fun <T> quietly(what: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("$what failed (${e.message})")
        null
    }

    /**
     * Shows [initial], then its stops. While the sheet stays open and the device is online, the vehicle of each ride
     * leg ([rides], by leg index) is looked up now and every [VEHICLE_POLL_MS] ([MAP_POLL_MS] while the map is open,
     * from downloads at most [MAP_VEHICLE_CACHE] old, so a new feed shows within about 10 s); only for rides planned today, since
     * the feed has no position for another day, and only within [pollWindow] (waits for its start in steps of a minute, ends after it). Paused while the app is not visible ([setVisible]). A new details
     * request or [hideDetails] ends it. While the map is open ([mapOpen]) each poll also finds every vehicle on the
     * ride's lines ([Details.lineVehicles]; the same vehicle download, so no extra request), and opening the map polls
     * right away.
     */
    private fun openDetails(
        initial: Details,
        stops: suspend () -> List<Pair<Leg, List<StopTime>>>,
        rides: Map<Int, Leg>,
        vehicle: suspend (Int, kotlin.time.Duration) -> VehicleView?,
    ) {
        detailsJob?.cancel()
        pathJob?.cancel()
        mapOpen.value = false
        _details.value = initial
        val today = nowLocal().date
        val poll = rides.values.any { it.from.depPlanned?.date == today || it.to.arrPlanned?.date == today }
        detailsJob = viewModelScope.launch {
            launch {
                // Positions for the map; a failure there still shows the stops.
                val legs = quietly("stops") { stops() }?.let { quietly("stop positions") { repo.withCoords(it) } ?: it }
                _details.update { if (legs == null) it?.copy(loading = false) else it?.copy(legs = legs, loading = false) }
                // The whole runs (street geometry, times for a bus without GPS); a bus already missing is placed now.
                val runs = repo.rideRuns(legs ?: return@launch, initial.departure)
                if (runs.isEmpty()) return@launch
                val online = poll && repo.isOnline()
                _details.update { d ->
                    d?.copy(runs = runs, vehicles = if (online && visible.value) withEstimates(d.vehicles, rides.keys, d.copy(runs = runs), nowLocal()) else d.vehicles)
                }
            }
            if (!poll) return@launch
            // The ride's lines as GTFS routes, looked up the first time the map is open (stops loaded by then).
            var lines: List<LineRoutes>? = null
            val tracker = HeadingTracker()
            while (isActive) {
                visible.first { it } // in the background: wait, then poll right away
                // Outside the window there is no bus to see: past it the ride is over, before it we wait. The window is
                // taken from the stops once they are loaded (a trip may have started before the boarding stop), and the
                // wait is in short steps against the wall clock: a long delay runs on uptime, which stops while the phone sleeps.
                val shown = _details.value ?: initial
                val window = pollWindow(shown)
                val now = clock()
                if (window != null && shown.loading && now !in window) {
                    // The stops decide: the first times may be only the boarding stop's.
                    _details.first { it?.loading != true }
                    continue
                }
                if (window != null && now >= window.endExclusive) {
                    _details.update { it?.copy(vehicles = emptyMap(), lineVehicles = null) }
                    return@launch
                }
                if (window != null && now < window.start) {
                    delay(minOf(window.start.toInstant(ZONE) - now.toInstant(ZONE), WINDOW_WAIT_STEP))
                    continue
                }
                val withLines = mapOpen.value
                val maxAge = if (withLines) MAP_VEHICLE_CACHE else 20.seconds
                // Offline: no request, and a position that can no longer be refreshed is not kept.
                val online = repo.isOnline()
                val found = if (online) rides.keys.mapNotNull { i -> vehicle(i, maxAge)?.let { i to it } }.toMap() else emptyMap()
                // GPS first; a ride without one is placed by its live times where they are monitored.
                val vehicles = if (online) _details.value?.let { withEstimates(found, rides.keys, it, nowLocal()) } ?: found else found
                val others = if (online && withLines) {
                    val l = lines ?: repo.lineRoutes(rideStops(rides)).also { if (_details.value?.loading == false) lines = it }
                    repo.lineVehicles(l, vehicles.values.map { it.state }, maxAge)
                } else {
                    null
                }
                // Where each vehicle went since the last poll: the heading of those whose feed gives no better one.
                val positions = HashMap<String, GeoPoint>()
                others?.forEach { l -> l.vehicles.forEach { positions[it.key] = GeoPoint(it.lat, it.lon) } }
                vehicles.values.forEach { v -> wgs84(v.state.lat, v.state.lon)?.let { (la, lo) -> positions[v.state.vehicleKey] = GeoPoint(la, lo) } }
                val moved = tracker.update(positions)
                _details.update {
                    it?.copy(
                        vehicles = if (visible.value) vehicles else emptyMap(),
                        lineVehicles = others.takeIf { visible.value && mapOpen.value },
                        polledAt = nowLocal(),
                        moved = moved,
                    )
                }
                // The next poll, or earlier when the app leaves the screen or the map opens.
                withTimeoutOrNull(if (withLines) MAP_POLL_MS else VEHICLE_POLL_MS) {
                    combine(visible, mapOpen) { v, m -> !v || (m && !withLines) }.first { it }
                }
            }
        }
    }

    /** The ride legs [rides] with their stops as loaded in the open details (the leg's own ends until then). */
    private fun rideStops(rides: Map<Int, Leg>): List<Pair<Leg, List<StopTime>>> {
        val legs = _details.value?.legs.orEmpty()
        return rides.map { (i, leg) -> leg to legs.getOrNull(i)?.second.orEmpty() }
    }

    /** What a reminder for the opened details would be (first ride of a journey), if it is far enough away. */
    fun reminderFor(d: Details): Reminder? {
        val name = d.departure?.let { dep -> repo.station(dep.stationId)?.name ?: _state.value.from?.name ?: return null }
        return departureReminder(d, nowLocal(), reminderLead.value, name)
    }

    /**
     * The get-off alarm for stop [stop] of ride leg [leg] of the opened details, or null when there is none to
     * offer (the boarding stop, a walk, no stop id, or the arrival less than the lead time away and not already set).
     */
    fun arrivalReminderFor(d: Details, leg: Int, stop: StopTime): Reminder? = arrivalReminder(d, leg, stop, nowLocal(), reminders.value)

    /** The get-off alarm for where a connection ends (its last ride), shown as a button; null for a departure. */
    fun destinationReminderFor(d: Details): Reminder? {
        if (d.departure != null) return null
        val i = d.legs.indexOfLast { it.first.mode != Mode.WALK }.takeIf { it >= 0 } ?: return null
        return arrivalReminderFor(d, i, d.legs[i].first.to)
    }

    fun toggleReminder(r: Reminder) {
        if (r.key in reminders.value) reminderStore.remove(r.key) else reminderStore.add(r)
    }

    /**
     * The app is on screen (Android: started; iOS: scene active). While it is not, the details sheet does not poll
     * vehicle positions (no mobile data in the background) and shows none, since they would go stale.
     */
    fun setVisible(visible: Boolean) {
        this.visible.value = visible
        if (!visible) _details.update { it?.copy(vehicles = emptyMap(), lineVehicles = null) }
    }

    /**
     * The map of the open details was opened: fetches a departure's way along the streets (online only, once per
     * opened sheet; a failure leaves the straight lines and is tried again on the next open). Journeys come with theirs.
     */
    fun mapOpened() {
        val d = _details.value ?: return
        // The vehicle poll now also fetches every vehicle of the ride's lines (and polls right away).
        mapOpen.value = true
        val dep = d.departure ?: return
        if (0 in d.paths || pathJob?.isActive == true) return
        pathJob = viewModelScope.launch {
            val path = repo.departurePath(dep) ?: return@launch
            _details.update { if (it?.departure === dep) it.copy(paths = it.paths + (0 to path)) else it }
        }
    }

    /** The map was closed: the other vehicles of the line are no longer fetched, and dropped. */
    fun mapClosed() {
        mapOpen.value = false
        _details.update { it?.copy(lineVehicles = null) }
    }

    /**
     * "Departures from here" on a stop of the map: the details close and that stop's board shows, now and without a
     * destination ([pick]). Ignored for a stop the app does not know.
     */
    fun departuresFrom(stationId: String) {
        val st = repo.station(stationId) ?: return
        hideDetails()
        _state.update { it.copy(to = null, time = null, arriveBy = false) }
        pick(PickTarget.FROM, st)
    }

    fun hideDetails() {
        mapOpen.value = false
        pathJob?.cancel()
        pathJob = null
        detailsJob?.cancel()
        detailsJob = null
        _details.value = null
    }

    // ---------------------------------------------------------------- offline data
    fun downloadTimetable() = actions.downloadTimetable()

    fun setWifiOnly(v: Boolean) {
        prefs.setWifiOnly(v)
        actions.wifiOnlyChanged(v)
    }

    // ---------------------------------------------------------------- settings
    fun setTheme(v: app.postauto.data.ThemeMode) = prefs.setTheme(v)

    fun setDynamicColor(v: Boolean) = prefs.setDynamicColor(v)

    /** Only affects new reminders; existing ones keep the lead they were set with. */
    fun setReminderLead(minutes: Int) = prefs.setReminderLead(minutes)

    /** Turning it on should follow a granted notification permission (the screens ask first). */
    fun setDisruptionAlerts(on: Boolean) {
        if (on == prefs.disruptionAlerts.value) return
        prefs.setDisruptionAlerts(on)
        actions.disruptionAlertsChanged(on)
    }

    fun clearRecents() = prefs.clearRecents()

    /** Rebuilds the stop names in the chosen language, renames what is saved and on screen, and reloads. */
    fun setStopNames(v: app.postauto.data.StopNames) {
        if (v == prefs.stopNames.value) return
        prefs.setStopNames(v)
        viewModelScope.launch {
            repo.refreshNames()
            prefs.renameStations(repo::station)
            _state.update { s ->
                s.copy(from = s.from?.let { repo.station(it.id) ?: it }, to = s.to?.let { repo.station(it.id) ?: it })
            }
            if (_state.value.from != null) load()
            actions.favoritesChanged() // widgets show stop names
        }
    }

    private companion object {
        const val VEHICLE_POLL_MS = 30_000L

        /** The longest single wait for a ride's poll window to open; the clock is looked at again after each. */
        val WINDOW_WAIT_STEP = 60.seconds

        /** While the map is open; see [MAP_VEHICLE_CACHE]. */
        const val MAP_POLL_MS = 10_000L
        /** Rows per departures request (the repository's default board size). */
        const val DEPARTURE_PAGE = 40
        /** Pages one "Earlier"/"Later" tap fetches at most to find [STEP_ROWS] rows (a filtered line that runs rarely). */
        const val MAX_FETCHES = 4
    }
}

sealed interface NearbyState {
    data object Idle : NearbyState
    data object Locating : NearbyState
    data class Found(val stops: List<Pair<Station, Int>>) : NearbyState
    data class Failed(val reason: Reason) : NearbyState

    enum class Reason { NO_LOCATION, NO_TIMETABLE, NONE_CLOSE, DENIED }
}
