package app.postauto.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.concurrent.Volatile

/** Queries over the schema written by [GtfsImporter]. Thread-safe as long as [sql] is. */
class OfflineTimetable(private val sql: Sql) : AutoCloseable {

    val meta: Map<String, String> = sql.query("SELECT key, value FROM meta") { it.str(0)!! to (it.str(1) ?: "") }.toMap()

    val validFrom: LocalDate? = meta["valid_from"]?.toIntOrNull()?.takeIf { it > 0 }?.let(::ymdToDate)
    val validTo: LocalDate? = meta["valid_to"]?.toIntOrNull()?.takeIf { it > 0 }?.let(::ymdToDate)

    /** False for databases imported before GTFS ids were kept: their route/trip tables have no gid column. */
    val hasRealtimeIds: Boolean = meta["rt_ids"] == "1"

    /**
     * False for databases imported before wheelchair and bike info was kept (no `trip.access` column): every trip is
     * then unknown, and the next update fills it in.
     */
    val hasTripAccess: Boolean = sql.query("PRAGMA table_info(trip)") { it.str(1) }.contains("access")

    /**
     * False for databases imported before trips' street geometry was kept (no `shape` table): the map then draws
     * straight lines offline, and the store re-imports (see `TimetableStore.needsShapes`).
     */
    val hasShapes: Boolean = meta["shapes"] == GtfsImporter.SHAPES_VERSION

    /** The `trip t` column with the packed [TripAccess], or NULL where the database has none. */
    private val accessColumn = if (hasTripAccess) "t.access" else "NULL"

    private val stationIds = HashMap<String, Int>()
    private val stationGids: Array<String>
    private val stationNames: Array<String>

    init {
        val rows = sql.query("SELECT id, gid, name FROM station ORDER BY id") { Triple(it.int(0), it.str(1)!!, it.str(2) ?: "") }
        val size = (rows.maxOfOrNull { it.first } ?: 0) + 1
        stationGids = Array(size) { "" }
        stationNames = Array(size) { "" }
        rows.forEach { (id, gid, name) ->
            stationIds[gid] = id
            stationGids[id] = gid
            stationNames[id] = name
        }
    }

    private val calendar: ServiceCalendar = run {
        val weekly = sql.query("SELECT id, days, start, end_ FROM service") {
            it.int(0) to ServiceCalendar.Weekly(it.int(1), it.int(2), it.int(3))
        }.toMap()
        // One date's exceptions when it is first needed (service_date_date index), not all of them at opening.
        ServiceCalendar(weekly) { ymd ->
            sql.query("SELECT service, type FROM service_date WHERE date = $ymd") {
                ServiceCalendar.Exception(it.int(0), it.int(1))
            }
        }
    }

    /** Display name for a station id; set by the app to prefer German names. */
    @Volatile
    var displayName: (String) -> String? = { null }

    private fun nameOf(stationId: Int): String {
        val gid = stationGids.getOrElse(stationId) { "" }
        return displayName(gid) ?: stationNames.getOrElse(stationId) { gid }
    }

    fun stations(): List<Station> = stationIds.map { (gid, id) -> Station(gid, stationNames[id]) }

    fun hasStation(gid: String) = gid in stationIds

    private val coords: Pair<DoubleArray, DoubleArray> by lazy {
        val lat = DoubleArray(stationGids.size) { Double.NaN }
        val lon = DoubleArray(stationGids.size) { Double.NaN }
        sql.query("SELECT id, lat, lon FROM station WHERE lat IS NOT NULL AND lon IS NOT NULL AND lat <> 0") {
            Triple(it.int(0), it.double(1), it.double(2))
        }.forEach { (id, la, lo) ->
            lat[id] = la
            lon[id] = lo
        }
        lat to lon
    }

    /** The display name of station [gid], null when the timetable does not know it. */
    fun stationName(gid: String): String? = stationIds[gid]?.let(::nameOf)

    /** WGS84 position of a station, or null when unknown. */
    fun coordOf(gid: String): Pair<Double, Double>? {
        val id = stationIds[gid] ?: return null
        val (la, lo) = coords
        return wgs84(la[id], lo[id])
    }

    /**
     * Stations near a position, nearest first. With [servedFrom], only stations with a departure within the next
     * 24 h (seasonal stops, e.g. summer-only lines, are skipped in winter).
     */
    fun nearby(lat: Double, lon: Double, limit: Int = 8, maxMeters: Int = 2000, servedFrom: LocalDateTime? = null): List<Nearby> {
        val (la, lo) = coords
        val candidates = nearest(stationGids.asList(), la, lo, lat, lon, limit * 5, maxMeters).filter { it.stationId.isNotEmpty() }
        if (servedFrom == null) return candidates.take(limit)
        return candidates.asSequence()
            .filter { n -> departures(n.stationId, servedFrom, 1).any { it.planned < servedFrom.plusHours(24) } }
            .take(limit)
            .toList()
    }

    fun covers(date: LocalDate): Boolean =
        validFrom != null && validTo != null && !date.isBefore(validFrom) && !date.isAfter(validTo)

    /**
     * The earliest and latest departure of any trip, in GTFS seconds after its service day's midnight (the latest is
     * ≥ 86 400 with night buses); empty without any. Read lazily, once: the importer keeps no such value and `st` has
     * no index leading with `dep`, so it takes each station's first and last from `st(station, dep)` (a few ms; a
     * plain `MIN(dep)` scans the whole table).
     */
    private val depBounds: IntRange by lazy {
        sql.query(
            """SELECT MIN((SELECT MIN(dep) FROM st WHERE station = s.id)), MAX((SELECT MAX(dep) FROM st WHERE station = s.id))
               FROM station s""",
        ) { r -> if (r.isNull(0) || r.isNull(1)) IntRange.EMPTY else r.int(0)..r.int(1) }.singleOrNull() ?: IntRange.EMPTY
    }

    private val maxGtfsSeconds: Int get() = depBounds.takeUnless { it.isEmpty() }?.last ?: 0

    /**
     * Whether the timetable has data at [t]. Besides the days in range, this includes the small hours after the last
     * day, up to the last night bus of that day: GTFS times can pass 24:00, so a 24:05 trip of the last day runs at
     * 00:05 of the next calendar day.
     */
    fun covers(t: LocalDateTime): Boolean {
        if (covers(t.date)) return true
        val to = validTo ?: return false
        if (validFrom == null || t.date != to.plusDays(1)) return false
        val seconds = t.hour * 3600 + t.minute * 60 + t.second
        return seconds < maxGtfsSeconds - 86_400
    }

    private fun inList(svc: IntArray) = svc.joinToString(",")

    /** Service days whose trips can depart around [from]: yesterday (after-midnight trips), today, tomorrow. */
    private fun serviceDays(from: LocalDateTime) = listOf(-1L, 0L, 1L).map { from.toLocalDate().plusDays(it) }

    private fun secondsAfter(day: LocalDate, t: LocalDateTime) = gtfsSeconds(day, t)

    private fun at(day: LocalDate, seconds: Int): LocalDateTime = gtfsTime(day, seconds)

    fun departures(stationGid: String, from: LocalDateTime, limit: Int = 30): List<Departure> {
        val station = stationIds[stationGid] ?: return emptyList()
        val out = ArrayList<Departure>()
        for (day in serviceDays(from)) {
            val svc = calendar.active(day)
            if (svc.isEmpty()) continue
            val tMin = secondsAfter(day, from).coerceAtLeast(0)
            out += sql.query(
                """SELECT st.dep, r.short, r.type, t.headsign, t.dest, t.id, st.seq, $accessColumn
                   FROM st JOIN trip t ON t.id = st.trip JOIN route r ON r.id = t.route
                   WHERE st.station = $station AND st.dep >= $tMin AND st.seq < t.last_seq AND (st.flags & 1) = 0
                     AND t.service IN (${inList(svc)})
                   ORDER BY st.dep LIMIT $limit""",
            ) { r ->
                val dest = r.int(4)
                val access = TripAccess.decode(r.intOrNull(7))
                Departure(
                    planned = at(day, r.int(0)),
                    estimated = null,
                    line = r.str(1) ?: "",
                    mode = modeOfRouteType(r.int(2)),
                    destination = if (dest == station) r.str(3).orEmpty().ifBlank { nameOf(dest) } else nameOf(dest),
                    stationId = stationGid,
                    offlineRef = OfflineTripRef(r.int(5), day, r.int(6), null),
                    wheelchair = access.wheelchair,
                    bikes = access.bikes,
                )
            }
        }
        return out.sortedBy { it.planned }.take(limit)
    }

    private val planner by lazy {
        JourneyPlanner(sql, calendar, stationGids.size, { stationGids.getOrElse(it) { "" } }, ::nameOf, accessColumn, { depBounds })
    }

    /**
     * Connections from A to B: journeys with changes (and short walks) from the planner, plus every direct trip,
     * so a direct bus is never hidden behind a change that arrives a minute earlier. Results that are worse in
     * every respect than another one (leaves earlier, arrives later, more changes) are dropped.
     */
    fun connections(fromGid: String, toGid: String, from: LocalDateTime, limit: Int = 20): List<Connection> {
        val a = stationIds[fromGid] ?: return emptyList()
        val b = stationIds[toGid] ?: return emptyList()
        if (a == b) return emptyList()
        val all = (directConnections(fromGid, toGid, from, limit) + planner.journeys(a, b, from, limit))
            .filter { it.departure.planned != null && it.arrival.planned != null }
            .distinctBy(::connectionIdentity)
        return dropDominated(all)
            .sortedWith(compareBy({ it.departure.planned }, { it.arrival.planned }))
            .take(limit)
    }

    /** Connections arriving at or before [by] (an "arrive by" search); see [connectionsArrivingBy]. */
    fun connectionsArrivingBy(fromGid: String, toGid: String, by: LocalDateTime, limit: Int = 20): List<Connection> =
        connectionsArrivingBy(by, limit, pageSize = ARRIVE_BY_PAGE) { connections(fromGid, toGid, it, ARRIVE_BY_PAGE) }

    /**
     * Connections between two stops or places: a place (an address, a point of interest; [Station.isPlace]) is
     * reached on foot from the stops nearest to it, so a route to an address is planned offline too. Between two stops
     * as [connections]. Empty for a place without a position.
     */
    fun connections(from: Station, to: Station, at: LocalDateTime, limit: Int = 20): List<Connection> {
        if (!from.isPlace && !to.isPlace) return connections(from.id, to.id, at, limit)
        val a = end(from) ?: return emptyList()
        val b = end(to) ?: return emptyList()
        val all = planner.journeys(a, b, at, limit)
            .filter { it.departure.planned != null && it.arrival.planned != null }
            .distinctBy(::connectionIdentity)
        return dropDominated(all)
            .sortedWith(compareBy({ it.departure.planned }, { it.arrival.planned }))
            .take(limit)
    }

    /** As [connectionsArrivingBy] between stops, with either end a place. */
    fun connectionsArrivingBy(from: Station, to: Station, by: LocalDateTime, limit: Int = 20): List<Connection> =
        connectionsArrivingBy(by, limit, pageSize = ARRIVE_BY_PAGE) { connections(from, to, it, ARRIVE_BY_PAGE) }

    private fun end(s: Station): JourneyPlanner.End? =
        if (s.isPlace) {
            wgs84(s.lat, s.lon)?.let { (la, lo) -> JourneyPlanner.End.Point(s.id, s.name, la, lo) }
        } else {
            stationIds[s.id]?.let { JourneyPlanner.End.Stop(it) }
        }

    /** Direct connections (same vehicle) from A to B. */
    private fun directConnections(fromGid: String, toGid: String, from: LocalDateTime, limit: Int): List<Connection> {
        val a = stationIds[fromGid] ?: return emptyList()
        val b = stationIds[toGid] ?: return emptyList()
        if (a == b) return emptyList()
        val out = ArrayList<Pair<LocalDateTime, Connection>>()
        for (day in serviceDays(from)) {
            val svc = calendar.active(day)
            if (svc.isEmpty()) continue
            val tMin = secondsAfter(day, from).coerceAtLeast(0)
            out += sql.query(
                """SELECT x.dep, MIN(y.arr), r.short, r.type, t.headsign, t.dest, t.id, x.seq, y.seq, $accessColumn
                   FROM st x JOIN trip t ON t.id = x.trip JOIN route r ON r.id = t.route
                   JOIN st y ON y.trip = x.trip AND y.seq > x.seq AND y.station = $b AND (y.flags & 2) = 0
                   WHERE x.station = $a AND x.dep >= $tMin AND (x.flags & 1) = 0 AND t.service IN (${inList(svc)})
                   GROUP BY x.trip, x.seq
                   ORDER BY x.dep LIMIT $limit""",
            ) { r ->
                val dep = at(day, r.int(0))
                val arr = at(day, r.int(1))
                val dest = r.int(5)
                val access = TripAccess.decode(r.intOrNull(9))
                val leg = Leg(
                    line = r.str(2),
                    mode = modeOfRouteType(r.int(3)),
                    direction = if (dest == a) r.str(4).orEmpty() else nameOf(dest),
                    from = StopTime(fromGid, nameOf(a), null, null, dep, null),
                    to = StopTime(toGid, nameOf(b), arr, null, null, null),
                    offlineRef = OfflineTripRef(r.int(6), day, r.int(7), r.int(8)),
                    wheelchair = access.wheelchair,
                    bikes = access.bikes,
                )
                dep to Connection(listOf(leg))
            }
        }
        // A trip passing A twice before B (loop lines) yields two rows: keep the later boarding (shorter ride).
        return out.sortedBy { it.first }
            .groupBy { it.second.legs[0].offlineRef!!.let { ref -> ref.trip to ref.serviceDay } }
            .values.map { it.last() }
            .sortedBy { it.first }
            .map { it.second }
            .take(limit)
    }

    fun tripStops(ref: OfflineTripRef): List<StopTime> {
        val upper = ref.toSeq ?: Int.MAX_VALUE
        return sql.query(
            "SELECT station, arr, dep, seq FROM st WHERE trip = ${ref.trip} AND seq >= ${ref.fromSeq} AND seq <= $upper ORDER BY seq",
        ) { r ->
            val sid = r.int(0)
            val (la, lo) = coords
            StopTime(
                stationId = stationGids.getOrNull(sid),
                name = nameOf(sid),
                arrPlanned = r.intOrNull(1)?.let { at(ref.serviceDay, it) },
                arrEstimated = null,
                depPlanned = r.intOrNull(2)?.let { at(ref.serviceDay, it) },
                depEstimated = null,
                seq = r.int(3),
                lat = la.getOrNull(sid)?.takeIf { !it.isNaN() },
                lon = lo.getOrNull(sid)?.takeIf { !it.isNaN() },
            )
        }
    }

    /** Wheelchair and bike info of a trip; unknown in databases imported before it was kept. */
    fun access(ref: OfflineTripRef): TripAccess =
        if (!hasTripAccess) TripAccess.UNKNOWN
        else TripAccess.decode(sql.query("SELECT access FROM trip WHERE id = ${ref.trip}") { it.intOrNull(0) }.firstOrNull())

    /** GTFS trip_id of a trip, or null in databases without ids. */
    fun tripGid(ref: OfflineTripRef): String? =
        if (!hasRealtimeIds) null else sql.query("SELECT gid FROM trip WHERE id = ${ref.trip}") { it.str(0) }.firstOrNull()

    /** GTFS route_id of a trip, or null in databases without ids. */
    fun routeGidOfTrip(ref: OfflineTripRef): String? =
        if (!hasRealtimeIds) null
        else sql.query("SELECT r.gid FROM trip t JOIN route r ON r.id = t.route WHERE t.id = ${ref.trip}") { it.str(0) }.firstOrNull()

    fun routeShortByGid(gid: String): String? = routeShorts[gid]

    /**
     * GTFS route_id → short name, read once: an alert names up to hundreds of routes, and one query each (route.gid
     * has no index) cost a phone 80 ms per board.
     */
    private val routeShorts: Map<String, String?> by lazy {
        if (!hasRealtimeIds) emptyMap()
        else HashMap<String, String?>().apply {
            sql.query("SELECT gid, short FROM route WHERE gid IS NOT NULL") { it.str(0)!! to it.str(1) }.forEach { (g, s) -> put(g, s) }
        }
    }

    /**
     * GTFS route_ids that count as line [line] of a ride through [stationGids] (its stops), all directions and
     * variants: routes with that short name (case-insensitive, as [findTrip]) with trips serving at least one of
     * those stations. The station rule keeps out another town's line of the same name (Meran's "1" vs Bozen's "1")
     * and needs no agency, which the timetable does not keep. Routes of [mode] only, unless no route of that name
     * is of that mode (EFA and GTFS may class a line differently). Empty in databases without ids.
     */
    fun lineRouteGids(line: String, mode: Mode, stationGids: Collection<String>): Set<String> {
        if (!hasRealtimeIds || line.isBlank()) return emptySet()
        val ids = stationGids.mapNotNull { stationIds[it] }.distinct()
        if (ids.isEmpty()) return emptySet()
        val routes = sql.query(
            """SELECT DISTINCT r.gid, r.type FROM st JOIN trip t ON t.id = st.trip JOIN route r ON r.id = t.route
               WHERE st.station IN (${ids.joinToString(",")}) AND r.short = ? COLLATE NOCASE""",
            listOf(line),
        ) { r -> r.str(0)?.let { it to modeOfRouteType(r.int(1)) } }.filterNotNull()
        val sameMode = routes.filter { it.second == mode }
        return sameMode.ifEmpty { routes }.map { it.first }.toSet()
    }

    /**
     * Where the trips [tripGids] (GTFS trip_ids) go, by trip_id: the name of the last stop, as on the departure
     * boards, or the headsign for a loop (last stop = first stop). Trips the timetable does not know are left out.
     */
    fun tripDestinations(tripGids: Collection<String>): Map<String, String> {
        if (!hasRealtimeIds || tripGids.isEmpty()) return emptyMap()
        val wanted = tripGids.distinct()
        return wanted.chunked(500).flatMap { chunk ->
            sql.query(
                """SELECT t.gid, t.headsign, t.dest, (SELECT st.station FROM st WHERE st.trip = t.id ORDER BY st.seq LIMIT 1)
                   FROM trip t WHERE t.gid IN (${chunk.joinToString(",") { "?" }})""",
                chunk,
            ) { r ->
                val gid = r.str(0) ?: return@query null
                val dest = r.intOrNull(2)
                val headsign = r.str(1).orEmpty()
                val name = when {
                    dest == null -> headsign
                    dest == r.intOrNull(3) -> headsign.ifBlank { nameOf(dest) }
                    else -> nameOf(dest)
                }
                name.takeIf { it.isNotBlank() }?.let { gid to it }
            }.filterNotNull()
        }.toMap()
    }

    /**
     * The station gids of the trips [tripGids] (GTFS trip_ids) in stop order, each with its planned time in seconds
     * from the service day (departure, else arrival; null when it has none), by trip_id; unknown trips left out.
     */
    fun tripStationGids(tripGids: Collection<String>): Map<String, List<Pair<String, Int?>>> {
        if (!hasRealtimeIds || tripGids.isEmpty()) return emptyMap()
        return tripGids.distinct().chunked(500).flatMap { chunk ->
            sql.query(
                """SELECT t.gid, st.station, st.dep, st.arr FROM st JOIN trip t ON t.id = st.trip
                   WHERE t.gid IN (${chunk.joinToString(",") { "?" }}) ORDER BY t.gid, st.seq""",
                chunk,
            ) { r -> r.str(0)?.let { it to (stationGids.getOrElse(r.int(1)) { "" } to (r.intOrNull(2) ?: r.intOrNull(3))) } }.filterNotNull()
        }.groupBy({ it.first }, { it.second })
    }

    /**
     * GTFS trip_ids of the trips of the same route that leave the ride's boarding stop ([OfflineTripRef.fromSeq])
     * exactly [shiftSeconds] earlier on the same service day: the labels a vehicle on this trip may wrongly carry in
     * the vehicle feed (see [vehicleOn]). Empty in databases without ids.
     */
    fun shiftedTripGids(ref: OfflineTripRef, shiftSeconds: Int): List<String> {
        if (!hasRealtimeIds) return emptyList()
        val (station, dep, route) = sql.query(
            "SELECT st.station, st.dep, t.route FROM st JOIN trip t ON t.id = st.trip WHERE st.trip = ${ref.trip} AND st.seq = ${ref.fromSeq}",
        ) { r -> r.intOrNull(1)?.let { Triple(r.int(0), it, r.int(2)) } }.firstOrNull() ?: return emptyList()
        val svc = calendar.active(ref.serviceDay)
        if (svc.isEmpty()) return emptyList()
        return sql.query(
            """SELECT t.gid FROM st JOIN trip t ON t.id = st.trip
               WHERE st.station = $station AND st.dep = ${dep - shiftSeconds} AND t.route = $route AND t.id != ${ref.trip}
                 AND t.service IN (${inList(svc)})""",
        ) { it.str(0) }.filterNotNull()
    }

    /** The street geometry of a trip's whole run as [lat, lon] pairs (GTFS shape, simplified); null when it has none. */
    fun tripShape(ref: OfflineTripRef): List<Pair<Double, Double>>? = tripShape(ref.trip)

    private fun tripShape(trip: Int): List<Pair<Double, Double>>? {
        if (!hasShapes) return null
        val blob = sql.query("SELECT s.pts FROM trip t JOIN shape s ON s.id = t.shape WHERE t.id = $trip") { it.blob(0) }.firstOrNull() ?: return null
        return ShapeCodec.decode(blob).takeIf { it.size >= 2 }
    }

    /** The trip with GTFS trip_id [gid] run on service day [day] (the whole trip); null when unknown. */
    fun tripByGid(gid: String, day: LocalDate): OfflineTripRef? {
        if (!hasRealtimeIds) return null
        val trip = sql.query("SELECT id FROM trip WHERE gid = ?", listOf(gid)) { it.int(0) }.firstOrNull() ?: return null
        return OfflineTripRef(trip, day, 0, null)
    }

    /** Planned start of the trip at its first stop (departure, else arrival); null when the trip has no stops. */
    fun tripStart(ref: OfflineTripRef): LocalDateTime? =
        sql.query("SELECT dep, arr FROM st WHERE trip = ${ref.trip} ORDER BY seq LIMIT 1") { r -> r.intOrNull(0) ?: r.intOrNull(1) }
            .firstOrNull()?.let { at(ref.serviceDay, it) }

    /** Every stop of the whole trip (ignores the ref's from/to range). */
    fun tripStations(ref: OfflineTripRef): List<TripStation> =
        sql.query("SELECT seq, station, arr, dep FROM st WHERE trip = ${ref.trip} ORDER BY seq") { r ->
            val sid = r.int(1)
            val secs = r.intOrNull(3) ?: r.intOrNull(2) ?: 0
            val (la, lo) = coords
            val pos = wgs84(la[sid], lo[sid])
            TripStation(r.int(0), stationGids.getOrElse(sid) { "" }, nameOf(sid), at(ref.serviceDay, secs), pos?.first, pos?.second)
        }

    /**
     * Finds the timetable trip behind a (live) departure so its stops can be shown: the first same-line candidate,
     * else the only one of the same mode. With [strict] (realtime: never the wrong bus), only exactly one same-line
     * candidate is accepted; two same-line trips at the same second, or none, give null.
     */
    fun findTrip(stationGid: String, line: String, mode: Mode, planned: LocalDateTime, strict: Boolean = false): OfflineTripRef? {
        val station = stationIds[stationGid] ?: return null
        data class Cand(val ref: OfflineTripRef, val line: String, val mode: Mode)
        val cands = ArrayList<Cand>()
        for (day in listOf(planned.toLocalDate(), planned.toLocalDate().minusDays(1))) {
            val svc = calendar.active(day)
            if (svc.isEmpty()) continue
            val sec = secondsAfter(day, planned)
            cands += sql.query(
                """SELECT st.trip, st.seq, r.short, r.type FROM st JOIN trip t ON t.id = st.trip JOIN route r ON r.id = t.route
                   WHERE st.station = $station AND st.dep = $sec AND t.service IN (${inList(svc)})""",
            ) { Cand(OfflineTripRef(it.int(0), day, it.int(1), null), it.str(2) ?: "", modeOfRouteType(it.int(3))) }
        }
        val sameLine = cands.filter { it.line.equals(line, ignoreCase = true) }
        if (strict) return sameLine.singleOrNull()?.ref
        return (sameLine.firstOrNull() ?: cands.singleOrNull { it.mode == mode })?.ref
    }

    override fun close() = sql.close()
}

fun modeOfRouteType(t: Int): Mode = when (t) {
    2, 100, 101, 102, 103, 106, 109 -> Mode.TRAIN
    3, 700, 701, 702, 704, 715 -> Mode.BUS
    5, 6, 7, 1400, 1300 -> Mode.CABLEWAY
    else -> Mode.OTHER
}

/** Forward search page size for arrive-by searches. */
private const val ARRIVE_BY_PAGE = 20

/**
 * Drops connections that are worse in every respect than another one (leave earlier, arrive later, more changes).
 * Connections without planned times are kept.
 */
internal fun dropDominated(all: List<Connection>): List<Connection> {
    fun dominates(x: Connection, y: Connection): Boolean {
        val xd = x.departure.planned ?: return false
        val xa = x.arrival.planned ?: return false
        val yd = y.departure.planned ?: return false
        val ya = y.arrival.planned ?: return false
        return xd >= yd && xa <= ya && x.transfers <= y.transfers && (xd > yd || xa < ya || x.transfers < y.transfers)
    }
    return all.filter { y -> all.none { x -> x !== y && dominates(x, y) } }
}
