package app.postauto.data

import app.postauto.core.*
import app.postauto.core.Connection
import app.postauto.core.Departure
import app.postauto.core.EfaClient
import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.Notice
import app.postauto.core.OfflineTimetable
import app.postauto.core.Source
import app.postauto.core.Station
import app.postauto.core.StationIndex
import app.postauto.core.StopTime
import app.postauto.core.nowLocal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.atomicfu.locks.withLock
import io.ktor.client.HttpClient
import okio.FileSystem
import okio.IOException
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.offsetAt
import kotlinx.datetime.toInstant
import kotlin.jvm.JvmName
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Planned start of a ride's trip from (offline ref, station, line, mode, planned departure there); null when unknown. */
private typealias TripStart = (OfflineTripRef?, String?, String?, Mode, LocalDateTime) -> LocalDateTime?

/** [delaysAt]: time of the GTFS-RT trip-updates feed whose delays were applied to an offline board. */
data class Board<T>(
    val items: List<T>,
    val source: Source,
    val fetchedAt: LocalDateTime,
    val notices: List<Notice> = emptyList(),
    val delaysAt: LocalDateTime? = null,
)

/**
 * Where a ride's vehicle is now; [stopsAway] ≤ 0 means at or past the boarding stop. [fromTimes]: no GPS, the place
 * is estimated from the ride's live (monitored) times ([app.postauto.presentation.estimatedVehicle]).
 */
data class VehicleView(val state: VehicleState, val stopsAway: Int, val fromTimes: Boolean = false)

/**
 * How old a vehicle download may be while the map is open: the feed's header changes every 30 s, so the map's poll
 * every 10 s that may reuse a download up to 8 s old picks a new feed up within about 10 s.
 */
val MAP_VEHICLE_CACHE: Duration = 8.seconds

/**
 * How long a widget (Android and iOS) waits for one board. A slow link can spend the live step's whole deadline
 * ([Repository.LIVE_DEADLINE_MS], 10 s) and then the offline fallback's trip-updates download
 * ([Repository.TRIP_UPDATES_DEADLINE_MS], 12 s) before the board exists; a shorter budget turned that offline board into
 * "failed". It stays well below the Android widget's 60 s limit after which a load counts as dead with its process.
 */
const val WIDGET_LOAD_TIMEOUT_MS = 30_000L

/** Why nothing could be shown. */
sealed class NoDataException(msg: String) : Exception(msg) {
    class Offline : NoDataException("offline without timetable")
    class OutOfRange : NoDataException("date outside offline timetable")
    /** An address, POI or the current location is From or To: only live data (EFA) can route those. */
    class NeedsInternet : NoDataException("places need live data")
}

/**
 * Two independent sources: the on-device timetable (instant, always available) and EFA live data (delays,
 * cancellations, journeys with changes). The UI shows the timetable first and swaps in live data when it arrives.
 * Station names everywhere come from the bundled German/Italian name list when possible.
 */
class Repository(
    private val platform: Platform,
    val store: TimetableStore,
    private val http: HttpClient = sharedHttpClient,
    private val realtime: RealtimeClient = RealtimeClient(http),
    val alertStore: AlertStore = AlertStore(platform.dataDir, FileSystem.SYSTEM, realtime),
    /** "de" or "it": language of stop names (a user setting); by default follows the UI language. */
    private val nameLanguage: () -> String = { if (platform.language() == "it") "it" else "de" },
    /** Measures the pause before a failed index rebuild is tried again (a test advances it). */
    private val rebuildClock: TimeSource = TimeSource.Monotonic,
) {

    private val efa get() = EfaClient(http, language = if (italian()) "it" else "de")

    private fun italian() = nameLanguage() == "it"

    /** Language the current index was built for; the bundled names are read Italian-first for an Italian UI. */
    @kotlin.concurrent.Volatile
    private var indexItalian = italian()

    /** The language whose index rebuild last failed, and when: not tried again for [REBUILD_RETRY_MS]. */
    @kotlin.concurrent.Volatile
    private var failedRebuild: Pair<Boolean, TimeMark>? = null

    private fun bundled(italianFirst: Boolean): List<Station> =
        StationIndex.readTsv(platform.bundledStations(), italianFirst)

    private val _index = MutableStateFlow<StationIndex?>(null)
    val index: StateFlow<StationIndex?> = _index.asStateFlow()

    private val ready = CompletableDeferred<Unit>()

    init {
        store.onOpened = { tt -> rebuildIndex(tt) }
    }

    /**
     * Opens the timetable (which builds the station index, see [TimetableStore.onOpened]), then reads the stored
     * alerts; a first board only waits for the timetable. Without one, the index has the bundled names only. The
     * index is built once: building it from the bundled names first and again with the timetable's cost a phone about
     * 100 ms of app start.
     */
    suspend fun init() = withContext(IO) {
        try {
            try {
                store.open()
            } finally {
                if (_index.value == null) rebuildIndex(null)
            }
        } finally {
            ready.complete(Unit)
            alertStore.load() // never throws; also when the timetable could not be opened
            runCatching { _index.value?.warm() } // the search, off the first board's path (a failure shows there)
        }
    }

    /** Waits (briefly) until the timetable has been opened at app start. */
    suspend fun awaitReady() {
        withTimeoutOrNull(5_000) { ready.await() }
    }

    private fun rebuildIndex(tt: OfflineTimetable?) {
        val lang = italian()
        val names = bundled(lang)
        val stations = if (tt != null) StationIndex.merge(names, tt.stations()) else names
        val idx = StationIndex(stations)
        _index.value = idx
        indexItalian = lang // only once the new index stands, so a failed rebuild is tried again
        tt?.displayName = { idx[it]?.name }
    }

    /** The phone language or the stop-name setting changed while the app was running: rebuild names in the new language. */
    private fun ensureLanguage() {
        val lang = italian()
        if (indexItalian == lang) return
        // A persistent failure (a corrupt database) must not cost a rebuild and a log line on every keystroke.
        failedRebuild?.let { (failedLang, at) -> if (failedLang == lang && at.elapsedNow().inWholeMilliseconds < REBUILD_RETRY_MS) return }
        // Callers are UI coroutines without a handler: a failed rebuild (unreadable names, a broken timetable)
        // keeps the old index, whose names are in the old language, and is tried again after a minute.
        try {
            if (store.read { rebuildIndex(it) } == null) rebuildIndex(null)
            failedRebuild = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failedRebuild = lang to rebuildClock.markNow()
            Log.w("index", "rebuild for the new name language failed, keeping the old index: ${e::class.simpleName}: ${e.message}")
        }
    }

    /** Rebuilds the station names now if their language changed (after the stop-name setting changed). */
    suspend fun refreshNames() = withContext(IO) { ensureLanguage() }

    /** Reads only the current index: callable from the main thread, never takes the store lock. */
    fun station(id: String): Station? = _index.value?.get(id)

    /** [preferred]: station ids ranked first among equally good matches (favourites, recent stops). */
    suspend fun search(q: String, preferred: Set<String> = emptySet()): List<Station> {
        // May wait for the store lock (swap or index rebuild in progress): that is blocking I/O, not CPU work.
        withContext(IO) { ensureLanguage() }
        return withContext(Dispatchers.Default) { _index.value?.search(q, preferred = preferred).orEmpty() }
    }

    fun isOnline(): Boolean = platform.isOnline()

    /**
     * Addresses and POIs from EFA for the picker, below the instant stop results. Empty when offline, on any failure
     * or after [PLACES_DEADLINE_MS]: they are an extra and must never hold up or break the stop search.
     */
    suspend fun searchPlaces(q: String): List<Station> {
        if (q.isBlank() || !isOnline()) return emptyList()
        val call = liveScope.async { efa.places(q.trim()) }
        return try {
            withTimeoutOrNull(PLACES_DEADLINE_MS) { call.await() }.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("efa", "places search failed: ${e::class.simpleName}: ${e.message}")
            emptyList()
        } finally {
            call.cancel()
        }
    }

    private fun rename(st: StopTime): StopTime = st.stationId?.let { station(it) }?.let { st.copy(name = it.name) } ?: st

    private fun rename(c: Connection) = Connection(
        c.legs.map { l -> l.copy(from = rename(l.from), to = rename(l.to), stops = l.stops.map(::rename)) },
    )

    // ---------------------------------------------------------------- offline (instant)

    /** Runs a query on the timetable; throws [NoDataException] if there is none or the date is not covered. */
    private suspend fun <T> offline(at: LocalDateTime?, query: (OfflineTimetable, LocalDateTime) -> List<T>): Board<T> =
        withContext(IO) {
            ensureLanguage()
            val now = nowLocal()
            val t = at ?: now
            val result = store.read { tt ->
                if (!tt.covers(t)) throw NoDataException.OutOfRange()
                query(tt, t)
            } ?: throw NoDataException.Offline()
            Board(result, Source.OFFLINE, now)
        }

    suspend fun offlineDepartures(stationId: String, at: LocalDateTime?, limit: Int = 40): Board<Departure> =
        offline(at) { tt, t -> tt.departures(stationId, if (at == null) t.minusMinutes(1) else t, limit) }
            .withStoredAlerts(stationId, at) { d -> listOf(d.offlineRef to d.line) }
            .let { b -> withContext(IO) { b.withStrike(at ?: b.fetchedAt) } }

    /** With [arriveBy] (only for a chosen [at]): the connections arriving at or before [at], the latest ones. */
    suspend fun offlineConnections(fromId: String, toId: String, at: LocalDateTime?, arriveBy: Boolean = false): Board<Connection> =
        offline(at) { tt, t ->
            if (arriveBy && at != null) tt.connectionsArrivingBy(fromId, toId, t, limit = 12) else tt.connections(fromId, toId, t, limit = 12)
        }
            .withStoredAlerts(fromId, at) { c -> c.legs.filter { it.mode != Mode.WALK }.map { it.offlineRef to it.line.orEmpty() } }
            .let { b -> withContext(IO) { b.withStrike(at ?: b.fetchedAt) } }

    /**
     * Connections with a place (an address, a point of interest) at either end, from the timetable: walked to or from
     * the nearest stops (see [OfflineTimetable.connections]). Shown at once, then replaced by EFA's. A place without a
     * position, with no stop within a kilometre, or without a timetable needs live data ([NoDataException.NeedsInternet]).
     */
    suspend fun offlinePlaceConnections(from: Station, to: Station, at: LocalDateTime?, arriveBy: Boolean = false): Board<Connection> {
        val b = try {
            offline(at) { tt, t ->
                if (arriveBy && at != null) tt.connectionsArrivingBy(from, to, t, limit = 12) else tt.connections(from, to, t, limit = 12)
            }
        } catch (_: NoDataException.Offline) {
            throw NoDataException.NeedsInternet() // no timetable yet: for a place, live data is the way
        }
        if (b.items.isEmpty()) throw NoDataException.NeedsInternet()
        // Stop alerts for where the rides start: the From stop, or (from a place) the first ride's stop.
        val stopId = if (!from.isPlace) from.id else b.items.firstNotNullOfOrNull { c -> c.legs.firstOrNull { it.mode != Mode.WALK }?.from?.stationId }
        val withAlerts = if (stopId == null) b else b.withStoredAlerts(stopId, at) { c -> c.legs.filter { it.mode != Mode.WALK }.map { it.offlineRef to it.line.orEmpty() } }
        return withContext(IO) { withAlerts.withStrike(at ?: withAlerts.fetchedAt) }
    }

    /**
     * Stored GTFS-RT alerts active at the board's time that name the station or a route of a shown ride, as notices.
     * A stop-level alert is attached to every shown line; a route alert to its own lines. Never throws.
     */
    private suspend fun <T> Board<T>.withStoredAlerts(
        stationId: String,
        at: LocalDateTime?,
        rides: (T) -> List<Pair<OfflineTripRef?, String>>,
    ): Board<T> {
        val stored = alertStore.alerts.value
        if (stored.isEmpty()) return this
        return try {
            withContext(IO) {
                val shown = items.flatMap(rides)
                val lines = shown.map { it.second }.filter { it.isNotEmpty() }.distinct()
                val lang = platform.language()
                val notices = store.read { tt ->
                    val routes = shown.mapNotNull { it.first }.distinctBy { it.trip }.mapNotNull(tt::routeGidOfTrip).toSet()
                    alertsFor(stored, stationId, routes, at ?: fetchedAt).map { a ->
                        val stopLevel = a.stopIds.any { stationOf(it) == stationId }
                        val alertLines = if (stopLevel) lines else a.routeIds.mapNotNull(tt::routeShortByGid).distinct()
                        Notice(a.title(lang), a.text(lang), alertLines, listOf(a.id), a.periods.ifEmpty { listOf(null to null) })
                    }
                }.orEmpty()
                copy(notices = notices)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("alerts", "notices failed: ${e.message}")
            this
        }
    }

    // ---------------------------------------------------------------- live (EFA)

    private val liveScope = CoroutineScope(SupervisorJob() + IO)

    /**
     * Runs a blocking network call with an overall deadline. Socket timeouts apply per address and per read,
     * so on a bad connection a request can hang far longer; the abandoned call finishes in the background.
     */
    private suspend fun <T> live(block: suspend () -> T): T {
        if (!isOnline()) throw IOException("no network")
        val call = liveScope.async { ensureLanguage(); block() }
        try {
            return withTimeoutOrNull(LIVE_DEADLINE_MS) { call.await() } ?: throw IOException("live data timed out")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("efa", "live request failed: ${e::class.simpleName}: ${e.message}")
            throw e
        } finally {
            call.cancel()
        }
    }

    /** Throws on any network / API problem; the caller decides what to keep showing. */
    suspend fun liveDepartures(stationId: String, at: LocalDateTime?, limit: Int = 40): Board<Departure> =
        live {
            val now = nowLocal()
            val cutoff = now.minusMinutes(1)
            val live = efa.departures(stationId, at ?: cutoff, limit)
            // EFA orders by timetable; riders care about when the bus actually leaves.
            val items = live.items.filter { at != null || it.effective >= cutoff }.sortedBy { it.effective }
            Board(withTripAccess(items) { tt, d -> tt.withAccess(d) }, Source.LIVE, now, validNotices(live.notices, at ?: now)).withStrike(at ?: now)
        }

    suspend fun liveConnections(fromId: String, toId: String, at: LocalDateTime?, arriveBy: Boolean = false): Board<Connection> =
        live {
            val now = nowLocal()
            // EFA also returns a few journeys *before* the requested time; when showing "now", drop the ones
            // that have already left (taking delays into account).
            val cutoff = now.minusMinutes(1)
            val by = at?.takeIf { arriveBy }
            val live = efa.connections(fromId, toId, at ?: now, count = 8, arriveBy = by != null)
            // Arrive by: EFA may add a journey or two arriving later; like the timetable, keep those due in time.
            val items = live.items
                .filter { at != null || (it.departure.estimated ?: it.departure.planned ?: cutoff) >= cutoff }
                .filter { c -> by == null || c.arrival.planned.let { it != null && it <= by } }
                .let { cs -> if (by == null) cs else cs.sortedBy { it.departure.planned } }
                .map(::rename)
            Board(withTripAccess(items) { tt, c -> Connection(c.legs.map { tt.withAccess(it) }) }, Source.LIVE, now, validNotices(live.notices, at ?: now)).withStrike(at ?: now)
        }

    /**
     * EFA's notices with their validity (see [withValidity]): from the stored GTFS-RT alerts their info ids name, else
     * from dates in their text. The stored alerts are refreshed on each board load (hourly); until the first fetch
     * the dates are used.
     */
    private fun validNotices(notices: List<Notice>, shownAt: LocalDateTime): List<Notice> {
        if (notices.isEmpty()) return notices
        val alerts = alertStore.alerts.value
        return notices.map { it.withValidity(alerts, shownAt.date) }
    }

    /**
     * Live rides with the wheelchair and bike info EFA does not give filled from their timetable trip (strict match, so
     * never another bus's). Unchanged without a timetable that has it, or on any failure.
     */
    private fun <T> withTripAccess(items: List<T>, fill: (OfflineTimetable, T) -> T): List<T> =
        try {
            store.read { tt -> if (tt.hasTripAccess) items.map { fill(tt, it) } else items } ?: items
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("live: trip access failed (${e.message})")
            items
        }

    /**
     * The board's rides marked "Guaranteed" / "May be cancelled" when a strike notice with readable guaranteed hours
     * came with it (see [Strike]); [shownAt]: the board's time, whose day is the strike day when the notice names none.
     * A trip's start comes from the timetable: the offline trip, else the strict match of the live ride (never another
     * bus's); without a timetable or match the departure at the shown stop stands in. Unchanged when there is no such
     * notice; on a timetable failure the rides are classified without it.
     */
    @JvmName("departuresWithStrike")
    private fun Board<Departure>.withStrike(shownAt: LocalDateTime): Board<Departure> =
        strikeRides(this, shownAt) { rules, start, d ->
            d.copy(strike = Strike.status(rules, d.line, d.cancelled, d.planned) { start(d.offlineRef, d.stationId, d.line, d.mode, d.planned) })
        }

    @JvmName("connectionsWithStrike")
    private fun Board<Connection>.withStrike(shownAt: LocalDateTime): Board<Connection> =
        strikeRides(this, shownAt) { rules, start, c ->
            Connection(
                c.legs.map { l ->
                    val departs = l.from.depPlanned ?: l.from.arrPlanned
                    if (l.mode == Mode.WALK || departs == null) l
                    else l.copy(strike = Strike.status(rules, l.line, l.cancelled, departs) { start(l.offlineRef, l.from.stationId, l.line, l.mode, departs) })
                },
            )
        }

    private fun <T> strikeRides(board: Board<T>, shownAt: LocalDateTime, mark: (List<StrikeRule>, TripStart, T) -> T): Board<T> {
        val rules = Strike.rules(board.notices, shownAt.date)
        if (rules.isEmpty()) return board
        val none: TripStart = { _, _, _, _, _ -> null }
        val items = try {
            store.read { tt ->
                val start: TripStart = { ref, stationId, line, mode, planned ->
                    val r = ref ?: if (stationId == null || mode == Mode.WALK) null else tt.findTrip(stationId, line.orEmpty(), mode, planned, strict = true)
                    r?.let(tt::tripStart)
                }
                board.items.map { mark(rules, start, it) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("strike: trip starts failed (${e.message})")
            null
        } ?: board.items.map { mark(rules, none, it) }
        return board.copy(items = items)
    }

    private fun OfflineTimetable.accessOf(stationId: String?, line: String?, mode: Mode, planned: LocalDateTime?): TripAccess {
        if (stationId == null || planned == null || mode == Mode.WALK) return TripAccess.UNKNOWN
        return findTrip(stationId, line.orEmpty(), mode, planned, strict = true)?.let(::access) ?: TripAccess.UNKNOWN
    }

    private fun OfflineTimetable.withAccess(d: Departure): Departure {
        if (d.wheelchair != null && d.bikes != null) return d
        val a = accessOf(d.stationId, d.line, d.mode, d.planned)
        return d.copy(wheelchair = d.wheelchair ?: a.wheelchair, bikes = d.bikes ?: a.bikes)
    }

    private fun OfflineTimetable.withAccess(leg: Leg): Leg {
        if (leg.mode == Mode.WALK || (leg.wheelchair != null && leg.bikes != null)) return leg
        val a = accessOf(leg.from.stationId, leg.line, leg.mode, leg.from.depPlanned)
        return leg.copy(wheelchair = leg.wheelchair ?: a.wheelchair, bikes = leg.bikes ?: a.bikes)
    }

    internal companion object {
        const val REBUILD_RETRY_MS = 60_000L
        const val LIVE_DEADLINE_MS = 10_000L
        const val PLACES_DEADLINE_MS = 4_000L
        const val TRIP_UPDATES_DEADLINE_MS = 12_000L
        val VEHICLE_CACHE = 20.seconds
        /** A failed vehicle download is retried sooner: the legs of one poll share it, a poll after reconnecting recovers. */
        val VEHICLE_FAILURE_CACHE = 5.seconds
        /** One trip-updates download (or failure) serves all boards for this long. */
        val TRIP_UPDATES_CACHE = 60.seconds
        /** A board shown first from the timetable reuses delays this old, so a 30 s refresh does not drop them. */
        val TRIP_UPDATES_REUSE = 120.seconds
        /** How far back a "now" board with delays looks for buses that are late enough to still be ahead. */
        const val LATE_LOOKBACK_MINUTES = 30L
        /** An estimated bus this close to a GPS bus of the same line is taken for that one. */
        const val ESTIMATE_NEAR_GPS_METERS = 400.0
    }

    // ---------------------------------------------------------------- combined (one shot: "load more", widget)

    private suspend fun <T> liveElseOffline(live: suspend () -> Board<T>, offline: suspend () -> Board<T>): Board<T> =
        try {
            live()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            offline()
        }

    suspend fun departures(stationId: String, at: LocalDateTime?, limit: Int = 40): Board<Departure> =
        liveElseOffline({ liveDepartures(stationId, at, limit) }, { backupDepartures(stationId, at, limit) })

    /** [liveOnly]: an end is a place (address, POI, location), which the offline timetable cannot route; then live or throw. */
    suspend fun connections(fromId: String, toId: String, at: LocalDateTime?, arriveBy: Boolean = false, liveOnly: Boolean = false): Board<Connection> =
        if (liveOnly) liveConnections(fromId, toId, at, arriveBy)
        else liveElseOffline({ liveConnections(fromId, toId, at, arriveBy) }, { backupConnections(fromId, toId, at, arriveBy) })

    /** WGS84 position of [st]: a place's own, a stop's from the timetable; null when unknown (no timetable). */
    suspend fun position(st: Station): Pair<Double, Double>? =
        wgs84(st.lat, st.lon) ?: if (st.isPlace) null else withContext(IO) { store.read { it.coordOf(st.id) } }

    /** Stops near a position with their distance in metres; null without an offline timetable (no coordinates). */
    suspend fun nearby(lat: Double, lon: Double): List<Pair<Station, Int>>? = withContext(IO) {
        ensureLanguage()
        store.read { tt -> tt.nearby(lat, lon, servedFrom = nowLocal()) }?.map { n -> (station(n.stationId) ?: Station(n.stationId, n.stationId)) to n.meters }
    }

    // ---------------------------------------------------------------- trip details

    /** Stops of a departure's trip, from its boarding stop onward. Live delay is applied to later stops. */
    suspend fun stopsOf(d: Departure): List<StopTime> = withContext(IO) {
        val stops = store.read { tt ->
            val ref = d.offlineRef ?: tt.findTrip(d.stationId, d.line, d.mode, d.planned)
            ref?.let { tt.tripStops(it) }
        }.orEmpty()
        val delay = d.estimated?.let { between(d.planned, it) } ?: return@withContext stops
        stops.map { s -> s.copy(arrEstimated = s.arrPlanned?.plusSeconds(delay.inWholeSeconds), depEstimated = s.depPlanned?.plusSeconds(delay.inWholeSeconds)) }
    }

    /**
     * The way of a live departure's whole run along the streets (EFA), for its map; null offline, for timetable
     * departures (no EFA ids), when EFA has none, and on any failure (logged).
     */
    suspend fun departurePath(d: Departure): List<Pair<Double, Double>>? {
        val line = d.lineId ?: return null
        val trip = d.tripCode ?: return null
        val stop = d.stopPointId ?: return null
        if (!isOnline()) return null
        return try {
            withTimeoutOrNull(LIVE_DEADLINE_MS) { efa.tripPath(line, trip, stop, d.planned) }?.takeIf { it.size >= 2 }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("map", "trip path failed: ${e::class.simpleName}: ${e.message}")
            null
        }
    }

    /**
     * The whole timetable run of each ride leg of [legs] (by index; walks and legs whose trip the timetable does not
     * know are left out), with the ride's live times carried over ([withLiveTimes]) and the run's street geometry
     * (GTFS shape): for the map's way offline, and the estimated position of a bus without GPS. [departure]: the
     * departure the details are of (its trip as the stop list found it). Never throws; empty without a timetable.
     */
    suspend fun rideRuns(legs: List<Pair<Leg, List<StopTime>>>, departure: Departure?): Map<Int, app.postauto.presentation.RideRun> = try {
        withContext(IO) {
            store.read { tt ->
                legs.withIndex().filter { it.value.first.mode != Mode.WALK }.mapNotNull { (i, ls) ->
                    val (leg, stops) = ls
                    val ref = if (i == 0 && departure != null) {
                        departure.offlineRef ?: tt.findTrip(departure.stationId, departure.line, departure.mode, departure.planned)
                    } else {
                        leg.offlineRef ?: run {
                            val id = leg.from.stationId ?: return@mapNotNull null
                            val at = leg.from.depPlanned ?: return@mapNotNull null
                            tt.findTrip(id, leg.line.orEmpty(), leg.mode, at, strict = true)
                        }
                    } ?: return@mapNotNull null
                    val whole = ref.copy(fromSeq = 0, toSeq = null)
                    val runStops = tt.tripStops(whole)
                    if (runStops.size < 2) return@mapNotNull null
                    val live = stops.ifEmpty { listOf(leg.from, leg.to) }
                    i to app.postauto.presentation.RideRun(
                        app.postauto.presentation.withLiveTimes(runStops, live),
                        tt.tripShape(whole).orEmpty(),
                        tt.tripGid(whole),
                    )
                }.toMap()
            }.orEmpty()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("map", "ride runs failed: ${e::class.simpleName}: ${e.message}")
        emptyMap()
    }

    suspend fun stopsOf(leg: Leg): List<StopTime> = withContext(IO) {
        if (leg.stops.isNotEmpty() || leg.mode == Mode.WALK) return@withContext leg.stops
        val ref = leg.offlineRef ?: return@withContext emptyList()
        store.read { it.tripStops(ref) }.orEmpty()
    }

    /**
     * The legs and stop lists with every missing position filled from the timetable's stations (by station id), for
     * the map; stops the timetable does not know (addresses, no timetable yet) stay without.
     */
    suspend fun withCoords(legs: List<Pair<Leg, List<StopTime>>>): List<Pair<Leg, List<StopTime>>> = withContext(IO) {
        store.read { tt ->
            fun StopTime.filled(): StopTime {
                if (lat != null && lon != null) return this
                val (la, lo) = stationId?.let(tt::coordOf) ?: return this
                return copy(lat = la, lon = lo)
            }
            legs.map { (leg, stops) -> leg.copy(from = leg.from.filled(), to = leg.to.filled()) to stops.map { it.filled() } }
        } ?: legs
    }

    // ---------------------------------------------------------------- realtime extras (GTFS-RT)

    /** Fetches the stored service alerts if they are older than [maxAge] (an hour by default). Never throws. */
    suspend fun refreshAlerts(maxAge: kotlin.time.Duration = 60.minutes) = alertStore.refreshIfOld(isOnline(), maxAge)

    /** Line name (route short name) of each GTFS-RT route id the timetable knows; empty without one. Never throws. */
    suspend fun routeLines(routeIds: Set<String>): Map<String, String> {
        if (routeIds.isEmpty()) return emptyMap()
        return try {
            withContext(IO) {
                store.read { tt -> routeIds.mapNotNull { id -> tt.routeShortByGid(id)?.let { id to it } }.toMap() }.orEmpty()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("alerts", "route names failed: ${e.message}")
            emptyMap()
        }
    }

    /** First stored alert active at [now] that names a stop point of this station; route-only alerts are ignored. */
    fun stationAlert(stationGid: String, now: LocalDateTime = nowLocal()): Alert? =
        alertStore.alerts.value.firstOrNull { a -> a.activeAt(now) && a.stopIds.any { stationOf(it) == stationGid } }

    /** A timetable trip run with its GTFS identity. */
    private class Resolved(val ref: OfflineTripRef, val key: TripKey)

    /** The trip ids a vehicle on this trip may carry instead of its own, one hour (or the UTC offset) earlier (see [vehicleOn]). */
    private fun OfflineTimetable.shiftedLabels(r: Resolved, planned: LocalDateTime?): Set<String> {
        val offset = planned?.let { ZONE.offsetAt(it.toInstant(ZONE)).totalSeconds } ?: 3600
        return setOf(3600, offset).filter { it > 0 }.flatMap { shiftedTripGids(r.ref, it) }.toSet()
    }

    /** The ride's timetable trip ([ref], else strictly looked up by station, line and time) and its GTFS ids; null without ids. */
    private fun OfflineTimetable.resolve(ref: OfflineTripRef?, stationId: String?, line: String?, mode: Mode, planned: LocalDateTime?): Resolved? {
        if (!hasRealtimeIds || mode == Mode.WALK) return null
        val r = ref ?: run {
            if (stationId == null || planned == null) return null
            findTrip(stationId, line.orEmpty(), mode, planned, strict = true)
        } ?: return null
        val trip = tripGid(r) ?: return null
        val route = routeGidOfTrip(r) ?: return null
        return Resolved(r, TripKey(trip, route, r.serviceDay))
    }

    /** Runs a GTFS-RT request with a deadline; null when offline or on any failure (logged). */
    private suspend fun <T> fetchRealtime(what: String, deadlineMs: Long, block: suspend () -> T): T? {
        if (!isOnline()) return null
        val call = liveScope.async { block() }
        return try {
            withTimeoutOrNull(deadlineMs) { call.await() } ?: run { Log.w("realtime", "$what timed out"); null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("realtime", "$what failed: ${e::class.simpleName}: ${e.message}")
            null
        } finally {
            call.cancel()
        }
    }

    private val vehicleMutex = Mutex()
    /** Last download attempt; a null feed is a failure, kept for the shorter [VEHICLE_FAILURE_CACHE]. */
    private var vehicleCache: Pair<TimeSource.Monotonic.ValueTimeMark, Feed<VehiclePosition>?>? = null

    /**
     * Vehicle positions, shared for [maxAge] (default [VEHICLE_CACHE]) so the legs of one ride need one download (a
     * failure for [VEHICLE_FAILURE_CACHE]). The open map asks for fresher ones ([MAP_VEHICLE_CACHE]).
     */
    private suspend fun vehicles(maxAge: Duration = VEHICLE_CACHE): Feed<VehiclePosition>? = vehicleMutex.withLock {
        vehicleCache?.let { (mark, feed) -> if (mark.elapsedNow() < (if (feed != null) maxAge else VEHICLE_FAILURE_CACHE)) return@withLock feed }
        val fetched = fetchRealtime("vehicle positions", LIVE_DEADLINE_MS) { realtime.vehicles() }
        // A bus the feed drops for a download or two stays (see keepMissingVehicles).
        val feed = fetched?.let { keepMissingVehicles(lastVehicles, it) }
        if (feed != null) lastVehicles = feed
        vehicleCache = TimeSource.Monotonic.markNow() to feed
        feed
    }

    /** The last vehicle download, with the vehicles kept from before it (see [keepMissingVehicles]). */
    private var lastVehicles: Feed<VehiclePosition>? = null

    /** Forgets the cached vehicle download or failure, so the next lookup asks again (tests do not wait 20 s). */
    internal suspend fun expireVehicleCache() = vehicleMutex.withLock { vehicleCache = null }

    /** Forgets the cached trip-updates download (tests). */
    internal suspend fun expireTripUpdatesCache() = tripUpdatesMutex.withLock { tripUpdatesCache = null }

    suspend fun vehicleFor(d: Departure, maxAge: Duration = VEHICLE_CACHE): VehicleView? =
        vehicleFor(d.offlineRef, d.stationId, d.line, d.mode, d.planned, maxAge)

    suspend fun vehicleFor(leg: Leg, maxAge: Duration = VEHICLE_CACHE): VehicleView? =
        vehicleFor(leg.offlineRef, leg.from.stationId, leg.line, leg.mode, leg.from.depPlanned, maxAge)

    /** Where the vehicle of this ride is: its trip (or the shifted label, see [vehicleOn]) + route + service day. Null on any failure. */
    private suspend fun vehicleFor(ref: OfflineTripRef?, stationId: String?, line: String?, mode: Mode, planned: LocalDateTime?, maxAge: Duration): VehicleView? {
        try {
            val (r, stations, shifted) = withContext(IO) {
                store.read { tt -> tt.resolve(ref, stationId, line, mode, planned)?.let { Triple(it, tt.tripStations(it.ref), tt.shiftedLabels(it, planned)) } }
            } ?: return null
            val feed = vehicles(maxAge) ?: return null
            val v = vehicleOn(r.key, stations, feed, shifted) ?: return null
            return VehicleView(v, stopsAway(r.ref.fromSeq, v, stations))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("realtime", "vehicle lookup failed: ${e::class.simpleName}: ${e.message}")
            return null
        }
    }

    /**
     * The lines of the ride legs [rides] (with their shown stops) as GTFS route ids, for the map's "other vehicles of
     * this line": one entry per line (legs of the same line and mode merged), see [OfflineTimetable.lineRouteGids].
     * Lines without a route are left out; empty without a timetable with ids. Never throws.
     */
    suspend fun lineRoutes(rides: List<Pair<Leg, List<StopTime>>>): List<LineRoutes> = try {
        withContext(IO) {
            store.read { tt ->
                rides.filter { (leg, _) -> leg.mode != Mode.WALK && !leg.line.isNullOrBlank() }
                    .groupBy { (leg, _) -> leg.line!!.uppercase() to leg.mode }
                    .mapNotNull { (_, same) ->
                        val (leg, _) = same.first()
                        val stations = same.flatMap { (l, stops) -> stops.mapNotNull { it.stationId } + listOfNotNull(l.from.stationId, l.to.stationId) }
                        tt.lineRouteGids(leg.line!!, leg.mode, stations).takeIf { it.isNotEmpty() }?.let { LineRoutes(leg.line, leg.mode, it) }
                    }
            }.orEmpty()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("realtime", "line routes failed: ${e::class.simpleName}: ${e.message}")
        emptyList()
    }

    /**
     * Every vehicle now on [lines] (all directions, see [lineVehicles]), from the shared vehicle download ([vehicles]);
     * [own]: the rider's vehicles found by [vehicleFor], marked as such; [maxAge]: how old a cached download may be.
     * Null offline or on any failure.
     */
    suspend fun lineVehicles(lines: List<LineRoutes>, own: Collection<VehicleState>, maxAge: Duration = VEHICLE_CACHE): List<LineVehicles>? {
        if (lines.isEmpty()) return null
        try {
            val feed = vehicles(maxAge) ?: return null
            val all = lines.flatMap { vehiclesOnRoutes(it.routeIds, feed) }
            val (destinations, stops, trips) = withContext(IO) {
                store.read { tt ->
                    // The stations of each vehicle's trip: its feed stop is mostly one it has passed (see drivingTo).
                    val trips = tt.tripStationGids(all.map { it.tripId })
                    val gids = (all.mapNotNull { it.stopId?.let(::stationOf) } + trips.values.flatten().map { it.first }).distinct()
                    val stops = gids.mapNotNull { gid ->
                        tt.stationName(gid)?.let { name -> val c = tt.coordOf(gid); gid to StopPlace(gid, name, c?.first, c?.second) }
                    }.toMap()
                    Triple(tt.tripDestinations(all.map { it.tripId }), stops, trips)
                }
            } ?: Triple(emptyMap<String, String>(), emptyMap(), emptyMap())
            val withGps = lines.map { lineVehicles(it, feed, destinations, own, stops, trips) }
            val estimated = estimatedLineVehicles(lines, feed, own, withGps)
            return withGps.mapIndexed { i, l -> l.copy(vehicles = l.vehicles + estimated[i]) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("realtime", "line vehicles failed: ${e::class.simpleName}: ${e.message}")
            return null
        }
    }

    /** Timetable runs (stops and shape) of trips by "trip_id|date", for [estimatedLineVehicles]; a few dozen at most. */
    private val runCache = LinkedHashMap<String, app.postauto.presentation.RideRun?>()
    private val runCacheLock = kotlinx.atomicfu.locks.reentrantLock()

    /**
     * Per line of [lines]: its buses that the trip-updates feed monitors (live times) but the vehicle feed [feed]
     * lacks, each placed by its times along its trip's way ([app.postauto.presentation.estimatedVehicle]) and marked
     * [LineVehicle.fromTimes]. GPS always wins: a trip in the vehicle feed is left out, and so is an estimate within
     * [ESTIMATE_NEAR_GPS_METERS] of a GPS vehicle of the line (it may be that bus under another trip's label, see
     * [vehicleOn]). The rider's own estimated ride (its trip label in [own]) is marked [LineVehicle.own].
     */
    private suspend fun estimatedLineVehicles(
        lines: List<LineRoutes>,
        feed: Feed<VehiclePosition>,
        own: Collection<VehicleState>,
        withGps: List<LineVehicles>,
    ): List<List<LineVehicle>> {
        val none = lines.map { emptyList<LineVehicle>() }
        val updates = tripUpdates() ?: return none
        val inFeed = feed.items.map { it.tripId }.toSet()
        val now = nowLocal()
        return lines.mapIndexed { li, line ->
            val candidates = updates.items.filter { it.routeId in line.routeIds && !it.cancelled && it.tripId !in inFeed }
            if (candidates.isEmpty()) return@mapIndexed emptyList()
            val gps = withGps[li].vehicles.map { app.postauto.presentation.GeoPoint(it.lat, it.lon) }
            val found = withContext(IO) {
                store.read { tt ->
                    val destinations = tt.tripDestinations(candidates.map { it.tripId })
                    candidates.mapNotNull { u ->
                        val run = cachedRun(tt, u.tripId, u.startDate) ?: return@mapNotNull null
                        val key = TripKey(u.tripId, u.routeId, u.startDate)
                        val live = run.stops.map { st ->
                            val seq = st.seq ?: return@map st
                            val dep = delayAt(key, seq, updates)?.delaySeconds
                            val arr = delayAt(key, seq, updates, arrival = true)?.delaySeconds
                            st.copy(
                                arrEstimated = (arr ?: dep)?.let { d -> st.arrPlanned?.plusSeconds(d.toLong()) },
                                depEstimated = (dep ?: arr)?.let { d -> st.depPlanned?.plusSeconds(d.toLong()) },
                            )
                        }
                        val v = app.postauto.presentation.estimatedVehicle(run.copy(stops = live), now)?.state ?: return@mapNotNull null
                        val at = app.postauto.presentation.GeoPoint(v.lat!!, v.lon!!)
                        if (gps.any { app.postauto.presentation.distanceMeters(it, at) < ESTIMATE_NEAR_GPS_METERS }) return@mapNotNull null
                        val stop = StopPlace(v.stationGid, v.name, run.stops.firstOrNull { it.seq == v.seq }?.lat, run.stops.firstOrNull { it.seq == v.seq }?.lon)
                        LineVehicle(
                            "t:${u.tripId}", at.lat, at.lon, destinations[u.tripId], now, now,
                            own = own.any { it.tripLabel == u.tripId }, status = v.status, stop = stop, fromTimes = true,
                        )
                    }
                }.orEmpty()
            }
            found
        }
    }

    /** The planned run of GTFS trip [tripId] on [day] with its shape, cached; null when the timetable does not know it. */
    private fun cachedRun(tt: OfflineTimetable, tripId: String, day: kotlinx.datetime.LocalDate): app.postauto.presentation.RideRun? {
        val key = "$tripId|$day"
        runCacheLock.withLock { if (key in runCache) return runCache[key] }
        val run = tt.tripByGid(tripId, day)?.let { ref ->
            tt.tripStops(ref).takeIf { it.size >= 2 }?.let { app.postauto.presentation.RideRun(it, tt.tripShape(ref).orEmpty(), tripId) }
        }
        runCacheLock.withLock {
            runCache[key] = run
            while (runCache.size > 64) runCache.remove(runCache.keys.first())
        }
        return run
    }

    /**
     * Live arrival for a get-off alarm ([ReminderKind.ARRIVAL]): GTFS-RT's delay at the stop where the rider gets
     * off (exact trip match), else the delay EFA reports at the boarding stop, carried to the arrival (only
     * while EFA still lists the departure). Null when neither knows; throws on EFA failures.
     */
    suspend fun liveArrival(r: Reminder): LiveTime? {
        val boardId = r.boardId ?: return null
        val boardPlanned = r.boardPlanned ?: return null
        val trip = withContext(IO) {
            store.read { tt ->
                tt.resolve(null, boardId, r.line, r.mode, boardPlanned)?.let { res ->
                    tt.tripStations(res.ref).firstOrNull { it.seq > res.ref.fromSeq && it.stationGid == r.stationId }?.let { res.key to it.seq }
                }
            }
        }
        if (trip != null) {
            val feed = tripUpdates()
            val delay = feed?.let { delayAt(trip.first, trip.second, it, arrival = true) }
            if (delay != null) {
                val at = r.planned.plus(delay)
                if (at != null || delay.cancelled) return LiveTime(at ?: r.estimate ?: r.planned, delay.cancelled)
            }
        }
        val dep = liveDepartures(boardId, boardPlanned.minusMinutes(1), limit = 30).items
            .firstOrNull { it.line == r.line && it.planned == boardPlanned } ?: return null
        val shift = dep.estimated?.let { between(dep.planned, it) } ?: return LiveTime(r.planned, dep.cancelled)
        return LiveTime(r.planned.plusSeconds(shift.inWholeSeconds), dep.cancelled)
    }

    private val tripUpdatesMutex = Mutex()
    /** Last download attempt; a null feed is a failure, also kept for [TRIP_UPDATES_CACHE] (no retry per refresh). */
    private var tripUpdatesCache: Pair<TimeSource.Monotonic.ValueTimeMark, Feed<TripUpdate>?>? = null
    @kotlin.concurrent.Volatile
    private var lastTripUpdates: Pair<TimeSource.Monotonic.ValueTimeMark, Feed<TripUpdate>>? = null

    /** The trip-updates feed (~240 KB), downloaded at most once per [TRIP_UPDATES_CACHE]. */
    private suspend fun tripUpdates(): Feed<TripUpdate>? = tripUpdatesMutex.withLock {
        tripUpdatesCache?.let { (mark, feed) -> if (mark.elapsedNow() < TRIP_UPDATES_CACHE) return@withLock feed }
        val feed = fetchRealtime("trip updates", TRIP_UPDATES_DEADLINE_MS) { realtime.tripUpdates() }
        val mark = TimeSource.Monotonic.markNow()
        tripUpdatesCache = mark to feed
        if (feed != null) lastTripUpdates = mark to feed
        feed
    }

    /** The last trip-updates feed if it was downloaded within [TRIP_UPDATES_REUSE]; never downloads. */
    private fun recentTripUpdates(): Feed<TripUpdate>? =
        lastTripUpdates?.let { (mark, feed) -> feed.takeIf { mark.elapsedNow() < TRIP_UPDATES_REUSE } }

    /** Trip updates for an offline board, or null when they cannot help (offline, no timetable ids, empty board). */
    private suspend fun tripUpdatesFor(b: Board<*>): Feed<TripUpdate>? {
        if (b.items.isEmpty() || !isOnline() || withContext(IO) { store.read { it.hasRealtimeIds } } != true) return null
        return tripUpdates()
    }

    private fun LocalDateTime.plus(d: RtDelay): LocalDateTime? = d.delaySeconds?.let { plusSeconds(it.toLong()) }

    /** [d] with its GTFS-RT delay or cancellation, or null when the feed has nothing for it. */
    private fun OfflineTimetable.delayed(d: Departure, feed: Feed<TripUpdate>): Departure? {
        val r = resolve(d.offlineRef, d.stationId, d.line, d.mode, d.planned) ?: return null
        val delay = delayAt(r.key, r.ref.fromSeq, feed) ?: return null
        val estimated = d.planned.plus(delay)
        if (!delay.cancelled && estimated == null) return null
        return d.copy(estimated = estimated ?: d.estimated, tracked = true, cancelled = d.cancelled || delay.cancelled)
    }

    /** Each ride leg's boarding stop, and its arrival when the leg's alighting stop is known; null when nothing applied. */
    private fun OfflineTimetable.delayed(c: Connection, feed: Feed<TripUpdate>): Connection? {
        var changed = false
        val legs = c.legs.map { leg ->
            val r = resolve(leg.offlineRef, leg.from.stationId, leg.line, leg.mode, leg.from.depPlanned) ?: return@map leg
            val dep = delayAt(r.key, r.ref.fromSeq, feed)
            val arr = r.ref.toSeq?.let { delayAt(r.key, it, feed, arrival = true) }
            val depAt = dep?.let { leg.from.depPlanned?.plus(it) }
            val arrAt = arr?.let { leg.to.arrPlanned?.plus(it) }
            val cancelled = dep?.cancelled == true || arr?.cancelled == true
            if (!cancelled && depAt == null && arrAt == null) return@map leg
            changed = true
            leg.copy(
                from = if (depAt != null) leg.from.copy(depEstimated = depAt) else leg.from,
                to = if (arrAt != null) leg.to.copy(arrEstimated = arrAt) else leg.to,
                tracked = true,
                cancelled = leg.cancelled || cancelled,
            )
        }
        return if (changed) Connection(legs) else null
    }

    private val Connection.effectiveDeparture: LocalDateTime get() = departure.estimated ?: departure.planned ?: LocalDateTime(1970, 1, 1, 0, 0)

    /**
     * Applies GTFS-RT delays and cancellations to an offline departure board (used when EFA failed), as it is.
     * Returns [b] unchanged when nothing applied or on any failure.
     */
    suspend fun withBackupDelays(b: Board<Departure>): Board<Departure> {
        val feed = tripUpdatesFor(b) ?: return b
        return applyDelays(b, feed, earlier = null, effective = { it.effective }) { tt, d -> tt.delayed(d, feed) }
    }

    @JvmName("withBackupDelaysConnections")
    suspend fun withBackupDelays(b: Board<Connection>): Board<Connection> {
        val feed = tripUpdatesFor(b) ?: return b
        return applyDelays(b, feed, earlier = null, effective = { it.effectiveDeparture }) { tt, c -> tt.delayed(c, feed) }
    }

    /**
     * The timetable board with GTFS-RT delays (EFA failed). With [cachedOnly] only a feed downloaded shortly before is
     * used and nothing is downloaded (the first board must never wait for realtime). For "now", a bus due up to
     * [LATE_LOOKBACK_MINUTES] ago stays on the board while its estimated time is not past; the board is then ordered by
     * estimated time. Without any applied delay the board is exactly [offlineDepartures].
     */
    suspend fun backupDepartures(stationId: String, at: LocalDateTime?, limit: Int = 40, cachedOnly: Boolean = false): Board<Departure> {
        val plain = offlineDepartures(stationId, at, limit)
        val feed = (if (cachedOnly) recentTripUpdates() else tripUpdatesFor(plain)) ?: return plain
        val earlier = if (at != null) null else { tt: OfflineTimetable ->
            val cutoff = plain.fetchedAt.minusMinutes(1)
            tt.departures(stationId, plain.fetchedAt.minusMinutes(LATE_LOOKBACK_MINUTES), limit = 200).filter { it.planned < cutoff }
        }
        return applyDelays(plain, feed, earlier, effective = { it.effective }) { tt, d -> tt.delayed(d, feed) }
    }

    /** Same as [backupDepartures] for connections. */
    suspend fun backupConnections(fromId: String, toId: String, at: LocalDateTime?, arriveBy: Boolean = false, cachedOnly: Boolean = false): Board<Connection> {
        val plain = offlineConnections(fromId, toId, at, arriveBy)
        val feed = (if (cachedOnly) recentTripUpdates() else tripUpdatesFor(plain)) ?: return plain
        val earlier = if (at != null) null else { tt: OfflineTimetable ->
            val start = plain.fetchedAt // the timetable board starts here
            tt.connections(fromId, toId, start.minusMinutes(LATE_LOOKBACK_MINUTES), limit = 12)
                .filter { c -> c.departure.planned.let { it != null && it < start } }
        }
        return applyDelays(plain, feed, earlier, effective = { it.effectiveDeparture }) { tt, c -> tt.delayed(c, feed) }
    }

    /**
     * [apply] returns the updated item, or null when the feed had nothing for it. With [earlier] (a "now" board: the
     * items before the board's window), those that got a delay keeping them at or after now − 1 min are added, and the
     * board keeps only items not yet gone by [effective] time, sorted by it.
     */
    private suspend fun <T> applyDelays(
        b: Board<T>,
        feed: Feed<TripUpdate>,
        earlier: ((OfflineTimetable) -> List<T>)?,
        effective: (T) -> LocalDateTime,
        apply: (OfflineTimetable, T) -> T?,
    ): Board<T> =
        try {
            withContext(IO) {
                store.read { tt ->
                    var any = false
                    val items = b.items.map { item -> apply(tt, item)?.also { any = true } ?: item }
                    if (earlier == null) {
                        if (any) b.copy(items = items, delaysAt = feed.at) else b
                    } else {
                        val cutoff = b.fetchedAt.minusMinutes(1)
                        val late = earlier(tt).mapNotNull { apply(tt, it) }.filter { effective(it) >= cutoff }
                        if (!any && late.isEmpty()) b
                        else b.copy(items = (late + items).filter { effective(it) >= cutoff }.sortedBy(effective), delaysAt = feed.at)
                    }
                } ?: b
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("realtime", "backup delays failed: ${e::class.simpleName}: ${e.message}")
            b
        }
}
