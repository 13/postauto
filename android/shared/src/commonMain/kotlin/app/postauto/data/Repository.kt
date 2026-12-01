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
import okio.IOException
import kotlinx.datetime.LocalDateTime

data class Board<T>(val items: List<T>, val source: Source, val fetchedAt: LocalDateTime, val notices: List<Notice> = emptyList())

/** Why nothing could be shown. */
sealed class NoDataException(msg: String) : Exception(msg) {
    class Offline : NoDataException("offline without timetable")
    class OutOfRange : NoDataException("date outside offline timetable")
}

/**
 * Two independent sources: the on-device timetable (instant, always available) and EFA live data (delays,
 * cancellations, journeys with changes). The UI shows the timetable first and swaps in live data when it arrives.
 * Station names everywhere come from the bundled German/Italian name list when possible.
 */
class Repository(private val platform: Platform, val store: TimetableStore) {

    private val efa get() = EfaClient(language = if (italian()) "it" else "de")

    private fun italian() = platform.language() == "it"

    /** Language the current index was built for; the bundled names are read Italian-first for an Italian UI. */
    @kotlin.concurrent.Volatile
    private var indexItalian = italian()

    private fun bundled(italianFirst: Boolean): List<Station> =
        StationIndex.readTsv(platform.bundledStations(), italianFirst)

    private val _index = MutableStateFlow<StationIndex?>(null)
    val index: StateFlow<StationIndex?> = _index.asStateFlow()

    private val ready = CompletableDeferred<Unit>()

    init {
        store.onOpened = { tt -> rebuildIndex(tt) }
    }

    suspend fun init() = withContext(IO) {
        try {
            rebuildIndex(null)
            store.open()
        } finally {
            ready.complete(Unit)
        }
    }

    /** Waits (briefly) until the timetable has been opened at app start. */
    suspend fun awaitReady() {
        withTimeoutOrNull(5_000) { ready.await() }
    }

    private fun rebuildIndex(tt: OfflineTimetable?) {
        val lang = italian()
        indexItalian = lang
        val names = bundled(lang)
        val stations = if (tt != null) StationIndex.merge(names, tt.stations()) else names
        val idx = StationIndex(stations)
        _index.value = idx
        tt?.displayName = { idx[it]?.name }
    }

    /** The phone language changed while the app was running: rebuild names in the new language. */
    private fun ensureLanguage() {
        if (indexItalian != italian()) {
            if (store.read { rebuildIndex(it) } == null) rebuildIndex(null)
        }
    }

    fun station(id: String): Station? {
        ensureLanguage()
        return _index.value?.get(id)
    }

    suspend fun search(q: String): List<Station> = withContext(Dispatchers.Default) {
        ensureLanguage()
        _index.value?.search(q).orEmpty()
    }

    fun isOnline(): Boolean = platform.isOnline()

    private fun rename(st: StopTime): StopTime = st.stationId?.let { station(it) }?.let { st.copy(name = it.name) } ?: st

    private fun rename(c: Connection) = Connection(
        c.legs.map { l -> l.copy(from = rename(l.from), to = rename(l.to), stops = l.stops.map(::rename)) },
    )

    // ---------------------------------------------------------------- offline (instant)

    /** Runs a query on the timetable; throws [NoDataException] if there is none or the date is not covered. */
    private suspend fun <T> offline(at: LocalDateTime?, query: (OfflineTimetable, LocalDateTime) -> List<T>): Board<T> =
        withContext(IO) {
            val now = nowLocal()
            val t = at ?: now
            val result = store.read { tt ->
                if (!tt.covers(t.toLocalDate())) throw NoDataException.OutOfRange()
                query(tt, t)
            } ?: throw NoDataException.Offline()
            Board(result, Source.OFFLINE, now)
        }

    suspend fun offlineDepartures(stationId: String, at: LocalDateTime?, limit: Int = 40): Board<Departure> =
        offline(at) { tt, t -> tt.departures(stationId, if (at == null) t.minusMinutes(1) else t, limit) }

    suspend fun offlineConnections(fromId: String, toId: String, at: LocalDateTime?): Board<Connection> =
        offline(at) { tt, t -> tt.connections(fromId, toId, t, limit = 12) }

    // ---------------------------------------------------------------- live (EFA)

    private val liveScope = CoroutineScope(SupervisorJob() + IO)

    /**
     * Runs a blocking network call with an overall deadline. Socket timeouts apply per address and per read,
     * so on a bad connection a request can hang far longer; the abandoned call finishes in the background.
     */
    private suspend fun <T> live(block: suspend () -> T): T {
        if (!isOnline()) throw IOException("no network")
        val call = liveScope.async { block() }
        try {
            return withTimeoutOrNull(LIVE_DEADLINE_MS) { call.await() } ?: throw IOException("live data timed out")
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
            Board(items, Source.LIVE, now, live.notices)
        }

    suspend fun liveConnections(fromId: String, toId: String, at: LocalDateTime?): Board<Connection> =
        live {
            val now = nowLocal()
            // EFA also returns a few journeys *before* the requested time; when showing "now", drop the ones
            // that have already left (taking delays into account).
            val cutoff = now.minusMinutes(1)
            val live = efa.connections(fromId, toId, at ?: now, count = 8)
            val items = live.items
                .filter { at != null || (it.departure.estimated ?: it.departure.planned ?: cutoff) >= cutoff }
                .map(::rename)
            Board(items, Source.LIVE, now, live.notices)
        }

    private companion object {
        const val LIVE_DEADLINE_MS = 10_000L
    }

    // ---------------------------------------------------------------- combined (one shot: "load more", widget)

    private suspend fun <T> liveElseOffline(live: suspend () -> Board<T>, offline: suspend () -> Board<T>): Board<T> =
        try {
            live()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            offline()
        }

    suspend fun departures(stationId: String, at: LocalDateTime?, limit: Int = 40): Board<Departure> =
        liveElseOffline({ liveDepartures(stationId, at, limit) }, { offlineDepartures(stationId, at, limit) })

    suspend fun connections(fromId: String, toId: String, at: LocalDateTime?): Board<Connection> =
        liveElseOffline({ liveConnections(fromId, toId, at) }, { offlineConnections(fromId, toId, at) })

    /** Stops near a position with their distance in metres; null without an offline timetable (no coordinates). */
    suspend fun nearby(lat: Double, lon: Double): List<Pair<Station, Int>>? = withContext(IO) {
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

    suspend fun stopsOf(leg: Leg): List<StopTime> = withContext(IO) {
        if (leg.stops.isNotEmpty() || leg.mode == Mode.WALK) return@withContext leg.stops
        val ref = leg.offlineRef ?: return@withContext emptyList()
        store.read { it.tripStops(ref) }.orEmpty()
    }
}
