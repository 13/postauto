package app.postauto.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.concurrent.Volatile
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Offline journeys with changes, using the Connection Scan Algorithm (Dibbelt et al.) over the imported timetable.
 *
 * A "connection" is one vehicle hop between two consecutive stops of a trip. All hops of a time window are loaded
 * once into flat arrays sorted by departure; each query is then a single linear scan (a few ms).
 * Times are seconds relative to the GTFS service-day base of the query date, so trips from the previous and next
 * service day (after midnight, DST days) fit on the same axis.
 */
internal class JourneyPlanner(
    private val sql: Sql,
    private val calendar: ServiceCalendar,
    private val stationCount: Int,
    private val gidOf: (Int) -> String,
    private val nameOf: (Int) -> String,
    /** SQL for the `trip t` column with the packed [TripAccess] ("NULL" in databases without it). */
    private val accessColumn: String = "NULL",
    /** Earliest and latest departure in the timetable (GTFS seconds of a service day); see [load]. */
    private val depBounds: () -> IntRange = { Int.MIN_VALUE..Int.MAX_VALUE },
) {
    // ------------------------------------------------------------------ walking between nearby stops

    private class Walks(val to: Array<IntArray>, val secs: Array<IntArray>)

    /** Station positions (NaN when unknown) and a grid of them for neighbour searches. */
    private class Positions(val lat: DoubleArray, val lon: DoubleArray, val grid: HashMap<Long, MutableList<Int>>) {
        /**
         * Stations other than [i] within [maxM] metres (straight line, local flat approximation) as (station, metres).
         * The grid cells cover 550 m: enough for every radius used here.
         */
        fun near(i: Int, maxM: Double): List<Pair<Int, Double>> =
            if (lat[i].isNaN()) emptyList() else near(lat[i], lon[i], maxM, except = i)

        /** Stations within [maxM] metres of a position (at most [POINT_WALK_M]: the grid search covers ±2 cells). */
        fun near(atLat: Double, atLon: Double, maxM: Double, except: Int = -1): List<Pair<Int, Double>> {
            val gy = (atLat / CELL).toInt()
            val gx = (atLon / CELL).toInt()
            val mPerDegLon = M_PER_DEG_LAT * cos(toRadians(atLat))
            val ry = if (maxM <= 550.0) 1 else 2
            val rx = if (maxM <= 550.0) 2 else 3
            val out = ArrayList<Pair<Int, Double>>()
            for (dy in -ry..ry) for (dx in -rx..rx) {
                grid[key(gy + dy, gx + dx)]?.forEach { j ->
                    if (j == except) return@forEach
                    val dyM = (lat[j] - atLat) * M_PER_DEG_LAT
                    val dxM = (lon[j] - atLon) * mPerDegLon
                    val d = sqrt(dyM * dyM + dxM * dxM)
                    if (d <= maxM) out += j to d
                }
            }
            return out
        }

        companion object {
            const val CELL = 0.005 // ≈ 550 m in latitude, ≈ 380 m in longitude here: 550 m is ±1 × ±2 cells, 1 km ±2 × ±3
            const val M_PER_DEG_LAT = 111_195.0
            fun key(a: Int, b: Int) = (a.toLong() shl 32) xor (b.toLong() and 0xffffffffL)
        }
    }

    private val positions: Positions by lazy {
        val lat = DoubleArray(stationCount) { Double.NaN }
        val lon = DoubleArray(stationCount) { Double.NaN }
        sql.query("SELECT id, lat, lon FROM station WHERE lat IS NOT NULL AND lon IS NOT NULL") {
            Triple(it.int(0), it.double(1), it.double(2))
        }.forEach { (id, la, lo) ->
            if (id < stationCount && la != 0.0) {
                lat[id] = la
                lon[id] = lo
            }
        }
        val grid = HashMap<Long, MutableList<Int>>()
        for (i in 0 until stationCount) {
            if (lat[i].isNaN()) continue
            grid.getOrPut(Positions.key((lat[i] / Positions.CELL).toInt(), (lon[i] / Positions.CELL).toInt())) { ArrayList() }.add(i)
        }
        Positions(lat, lon, grid)
    }

    /** Stops within [MAX_WALK_M] of each other, with a walking time (straight line × detour, slow pace, + buffer). */
    private val walks: Walks by lazy {
        val p = positions
        val to = Array(stationCount) { IntArray(0) }
        val secs = Array(stationCount) { IntArray(0) }
        for (i in 0 until stationCount) {
            val ns = p.near(i, MAX_WALK_M)
            to[i] = IntArray(ns.size) { ns[it].first }
            secs[i] = IntArray(ns.size) { (WALK_BUFFER_S + ns[it].second * WALK_DETOUR / WALK_SPEED_MPS).toInt() }
        }
        Walks(to, secs)
    }

    /**
     * The walks at the ends of a journey: from the origin [end] to a nearby stop (access), or from a nearby stop to the
     * destination [end] (egress), as station → seconds: the [END_WALK_STOPS] nearest stops within [END_WALK_M] (never
     * [other], the journey's other end: walking all the way stays the 400 m walk between stops). The time is the app's
     * walking estimate (`walkMinutes`: straight line × 1.3 at 80 m/min, whole minutes), as the stop picker and the
     * walk row show it; so Dorf Tirol → Meran Theaterplatz is 221 to Rennweg and a 2 min walk, as EFA and the official
     * app plan it, instead of a change at Meran station.
     */
    private fun endWalks(end: End, other: End): Map<Int, Int> {
        val near = when (end) {
            is End.Stop -> positions.near(end.index, END_WALK_M).filter { other !is End.Stop || it.first != other.index }
            // A place is never a stop: walk to the nearest ones, also a bit further (an address can be off the network),
            // and straight to the other end when that is a stop nearby.
            is End.Point -> positions.near(end.lat, end.lon, POINT_WALK_M)
        }
        return near.sortedBy { it.second }.take(END_WALK_STOPS).associate { (j, d) -> j to endWalkSeconds(d) }
    }

    /**
     * One end of a journey: a station (its index), or a place that is not a stop (an address, a point of interest),
     * reached on foot from the nearest stops. [gid] and [name] are what the journey's walk leg shows for it.
     */
    sealed interface End {
        data class Stop(val index: Int) : End
        data class Point(val gid: String, val name: String, val lat: Double, val lon: Double) : End
    }

    // ------------------------------------------------------------------ connections of a time window

    private class Timeline(
        val day: LocalDate,
        val lo: Int,
        val hi: Int,
        val from: IntArray,
        val to: IntArray,
        val dep: IntArray,
        val arr: IntArray,
        val trip: IntArray, // index into tripId/tripDay
        val seqFrom: IntArray,
        val seqTo: IntArray,
        val flags: ByteArray, // bit 0: no boarding at `from`, bit 1: no alighting at `to`
        val tripId: IntArray,
        val tripDay: Array<LocalDate>,
    ) {
        val size get() = dep.size

        /** First connection departing at or after [t]. */
        fun firstAtOrAfter(t: Int): Int {
            var a = 0
            var b = size
            while (a < b) {
                val m = (a + b) ushr 1
                if (dep[m] < t) a = m + 1 else b = m
            }
            return a
        }
    }

    @Volatile
    private var cached: Timeline? = null

    private fun timeline(day: LocalDate, t: Int): Timeline {
        cached?.let { if (it.day == day && t >= it.lo && t + REUSE_HORIZON_S <= it.hi) return it }
        val lo = t - t.mod(3600)
        return load(day, lo, lo + WINDOW_S).also { cached = it }
    }

    private class IntList(cap: Int = 1 shl 16) {
        var a = IntArray(cap)
        var n = 0
        fun add(v: Int) {
            if (n == a.size) a = a.copyOf(n * 2)
            a[n++] = v
        }
        operator fun get(i: Int) = a[i]
    }

    private fun load(day: LocalDate, lo: Int, hi: Int): Timeline {
        val base = gtfsBaseEpochSecond(day)
        val from = IntList(); val to = IntList(); val dep = IntList(); val arr = IntList()
        val trip = IntList(); val seqFrom = IntList(); val seqTo = IntList(); val flags = IntList()
        val tripId = IntList()
        val tripDay = ArrayList<LocalDate>()
        for (d in listOf(day.minusDays(1), day, day.plusDays(1))) {
            val svc = calendar.active(d)
            if (svc.isEmpty()) continue
            val off = (gtfsBaseEpochSecond(d) - base).toInt()
            val depFrom = lo - off - 3600
            val depUntil = hi - off
            // The day before has rows here only with night buses running this late, the day after only when the
            // window passes midnight: a day whose range misses every departure is not read at all.
            val bounds = depBounds()
            if (bounds.isEmpty() || depUntil < bounds.first || depFrom > bounds.last) continue
            // GtfsImporter stores `dep ?: arr` (GtfsImporter.kt, `ins.exec(trip, seq, station, arr ?: dep, dep ?: arr, ...)`),
            // so st.dep is NULL only when both times are; a plain `st.dep BETWEEN` loses nothing. The query plan is
            // chosen here (CROSS JOIN keeps the left table the outer loop), by how many rows the range holds:
            // - the query's own day, most of its service: trip by trip, only the day's running trips (about a
            //   quarter of all), each through st(trip, seq), already in order. Driven by `st` as SQLite would plan
            //   it, every row of the table is visited and its trip looked up: 3× slower (real feed, 2026-12).
            // - the day before or after: only the tail of its service day (night buses, the first early trips), few
            //   rows: each station's range through st(station, dep), then sorted. Trip by trip costs ~13 ms even
            //   when nothing is in range; this ~2 ms.
            // Rows of one trip inside a time range are contiguous (times only increase along a trip), so pairs of
            // consecutive returned rows are real hops even where the window cuts a trip.
            val services = svc.joinToString(",")
            val query = if (d == day) {
                """SELECT st.trip, st.seq, st.station, st.arr, st.dep, st.flags
                   FROM trip t CROSS JOIN st ON st.trip = t.id
                   WHERE t.service IN ($services) AND st.dep BETWEEN $depFrom AND $depUntil
                   ORDER BY t.id, st.seq"""
            } else {
                """SELECT st.trip, st.seq, st.station, st.arr, st.dep, st.flags
                   FROM station s CROSS JOIN st ON st.station = s.id AND st.dep BETWEEN $depFrom AND $depUntil
                   JOIN trip t ON t.id = st.trip
                   WHERE t.service IN ($services)
                   ORDER BY st.trip, st.seq"""
            }
            var prevTrip = -1
            var prevStation = 0
            var prevTime = 0
            var prevSeq = 0
            var prevNoPickup = false
            var inst = -1
            sql.query(query) { r ->
                val tr = r.int(0)
                val seq = r.int(1)
                val station = r.int(2)
                val a = r.intOrNull(3) ?: r.intOrNull(4) ?: return@query
                val dp = r.intOrNull(4) ?: a
                val fl = r.int(5)
                if (tr == prevTrip) {
                    from.add(prevStation); to.add(station)
                    dep.add(prevTime + off); arr.add(a + off)
                    trip.add(inst); seqFrom.add(prevSeq); seqTo.add(seq)
                    flags.add((if (prevNoPickup) 1 else 0) or (if (fl and 2 != 0) 2 else 0))
                } else {
                    inst = tripId.n
                    tripId.add(tr)
                    tripDay.add(d)
                }
                prevTrip = tr; prevStation = station; prevTime = dp; prevSeq = seq; prevNoPickup = fl and 1 != 0
            }
        }
        // Sort by departure; ties by arrival, then by position in the trip so a trip's hops stay in order.
        // Hops were appended in (service day, trip, seq) order, so for equal dep and arr the index itself is the
        // (trip, seqFrom) order: one primitive sort of packed keys replaces a boxed 4-key comparator.
        // Keys are relative to the smallest time seen (not `lo - 3600`: an arrival can precede the window's lower
        // bound when a stop has a long dwell or odd data), so both offsets are non-negative by construction.
        val n = dep.n
        require(n < (1 shl 22)) { "too many connections in one window: $n" }
        var minT = Int.MAX_VALUE
        for (i in 0 until n) minT = minOf(minT, dep[i], arr[i])
        val keys = LongArray(n)
        for (i in 0 until n) {
            val d = dep[i] - minT
            val a = arr[i] - minT
            require(d in 0 until (1 shl 20) && a in 0 until (1 shl 20)) { "connection time out of range: $d, $a" }
            keys[i] = (d.toLong() shl 43) or (a.toLong() shl 22) or i.toLong()
        }
        keys.sort()
        val order = IntArray(n) { (keys[it] and 0x3FFFFF).toInt() }
        fun IntList.sorted() = IntArray(n) { this[order[it]] }
        return Timeline(
            day, lo, hi,
            from.sorted(), to.sorted(), dep.sorted(), arr.sorted(), trip.sorted(), seqFrom.sorted(), seqTo.sorted(),
            ByteArray(n) { flags[order[it]].toByte() },
            tripId.a.copyOf(tripId.n), tripDay.toTypedArray(),
        )
    }

    // ------------------------------------------------------------------ the scan

    /** A ride from connection [board] to connection [exit] (same trip), or a walk between two stops. */
    private sealed interface RawLeg {
        data class Ride(val board: Int, val exit: Int) : RawLeg
        data class Walk(val from: Int, val to: Int, val start: Int, val end: Int) : RawLeg
    }

    private class RawJourney(val legs: List<RawLeg>, val dep: Int, val arr: Int)

    /** A place end's slot in the scan's arrays: past the stations, origin first. */
    private fun slot(end: End, origin: Boolean): Int = when (end) {
        is End.Stop -> end.index
        is End.Point -> if (origin) stationCount else stationCount + 1
    }

    private fun scan(tl: Timeline, from: End, to: End, t: Int): RawJourney? {
        val src = slot(from, origin = true)
        val dst = slot(to, origin = false)
        val inf = Int.MAX_VALUE
        val slots = stationCount + 2 // the stations, then the places at the ends (only ever reached on foot)
        val arrival = IntArray(slots) { inf }
        val ready = IntArray(slots) { inf } // earliest time one can board here (incl. change time)
        val enter = IntArray(slots) { -1 }
        val exit = IntArray(slots) { -1 }
        val walkFrom = IntArray(slots) { -1 }
        val boarded = IntArray(tl.tripId.size) { -1 }
        val w = walks

        arrival[src] = t
        ready[src] = t
        if (from is End.Stop) for (k in w.to[src].indices) {
            val n = w.to[src][k]
            arrival[n] = t + w.secs[src][k]
            ready[n] = arrival[n]
            walkFrom[n] = src
        }
        // Access: walking to one of the origin's nearest stops, at the walking estimate (quicker than a change walk).
        for ((n, secs) in endWalks(from, to)) {
            if (t + secs < arrival[n]) {
                arrival[n] = t + secs
                ready[n] = arrival[n]
                walkFrom[n] = src
            }
        }
        // Egress: from one of the destination's nearest stops on foot, once a ride gets there.
        val egress = IntArray(stationCount) { -1 }
        for ((n, secs) in endWalks(to, from)) egress[n] = secs

        var i = tl.firstAtOrAfter(t)
        while (i < tl.size) {
            val dp = tl.dep[i]
            if (dp >= arrival[dst]) break
            val tr = tl.trip[i]
            val fl = tl.flags[i].toInt()
            if (boarded[tr] == -1 && fl and 1 == 0 && ready[tl.from[i]] <= dp) boarded[tr] = i
            if (boarded[tr] != -1 && fl and 2 == 0) {
                val s = tl.to[i]
                val a = tl.arr[i]
                // At the destination a ride beats a walk that arrives at the same time: stay on the bus.
                if (a < arrival[s] || (s == dst && a == arrival[s] && walkFrom[s] != -1)) {
                    arrival[s] = a
                    ready[s] = a + CHANGE_S
                    enter[s] = boarded[tr]
                    exit[s] = i
                    walkFrom[s] = -1
                    val ws = w.to[s]
                    for (k in ws.indices) {
                        val n = ws[k]
                        val an = a + w.secs[s][k]
                        if (an < arrival[n]) {
                            arrival[n] = an
                            ready[n] = an
                            exit[n] = -1
                            walkFrom[n] = s
                        }
                    }
                    val e = egress[s]
                    if (e >= 0 && a + e < arrival[dst]) {
                        arrival[dst] = a + e
                        ready[dst] = a + e
                        exit[dst] = -1
                        walkFrom[dst] = s
                    }
                }
            }
            i++
        }
        if (arrival[dst] == inf) return null

        val legs = ArrayList<RawLeg>()
        var s = dst
        var guard = 0
        while (s != src && guard++ < 64) {
            val wf = walkFrom[s]
            if (wf != -1) {
                legs += RawLeg.Walk(wf, s, arrival[wf], arrival[s])
                s = wf
            } else {
                val e = exit[s]
                if (e == -1) return null
                val b = enter[s]
                legs += RawLeg.Ride(b, e)
                s = tl.from[b]
            }
        }
        if (s != src) return null
        legs.reverse()
        // An initial walk starts just in time for the first ride, not at the query time.
        val first = legs.first()
        if (first is RawLeg.Walk && legs.size > 1) {
            val next = legs[1] as? RawLeg.Ride
            if (next != null) {
                val start = tl.dep[next.board] - (first.end - first.start)
                legs[0] = first.copy(start = start, end = tl.dep[next.board])
            }
        }
        val dep = when (val l = legs.first()) {
            is RawLeg.Ride -> tl.dep[l.board]
            is RawLeg.Walk -> l.start
        }
        return RawJourney(legs, dep, arrival[dst])
    }

    /**
     * Up to [limit] journeys from [from]. For each arrival time the latest possible departure is chosen, so
     * nobody leaves early just to wait at a change.
     */
    fun journeys(src: Int, dst: Int, from: LocalDateTime, limit: Int): List<Connection> {
        if (src == dst || src !in 0 until stationCount || dst !in 0 until stationCount) return emptyList()
        return journeys(End.Stop(src), End.Stop(dst), from, limit)
    }

    /** As [journeys] between stations, with either end a place (see [End.Point]). */
    fun journeys(src: End, dst: End, from: LocalDateTime, limit: Int): List<Connection> {
        if (src == dst) return emptyList()
        val day = from.toLocalDate()
        val t0 = gtfsSeconds(day, from)
        val tl = timeline(day, t0)
        val out = ArrayList<RawJourney>()
        var cur = scan(tl, src, dst, t0) ?: return emptyList()
        while (out.size < limit) {
            if (cur.legs.none { it is RawLeg.Ride }) { // walking is enough: one answer
                out += cur
                break
            }
            var next: RawJourney? = null
            while (true) {
                val later = scan(tl, src, dst, cur.dep + 1)
                if (later != null && later.arr <= cur.arr) cur = later else { next = later; break }
            }
            out += cur
            cur = next ?: break
        }
        return toConnections(tl, out, src, dst)
    }

    // ------------------------------------------------------------------ to the app model

    private data class TripInfo(val line: String, val mode: Mode, val headsign: String, val dest: Int, val access: TripAccess)

    private fun toConnections(tl: Timeline, js: List<RawJourney>, src: End, dst: End): List<Connection> {
        val trips = js.flatMap { j -> j.legs.filterIsInstance<RawLeg.Ride>().map { tl.tripId[tl.trip[it.board]] } }.toSet()
        val info = if (trips.isEmpty()) emptyMap() else sql.query(
            """SELECT t.id, r.short, r.type, t.headsign, t.dest, $accessColumn FROM trip t JOIN route r ON r.id = t.route
               WHERE t.id IN (${trips.joinToString(",")})""",
        ) {
            it.int(0) to TripInfo(it.str(1).orEmpty(), modeOfRouteType(it.int(2)), it.str(3).orEmpty(), it.int(4), TripAccess.decode(it.intOrNull(5)))
        }.toMap()

        fun time(s: Int) = gtfsTime(tl.day, s)
        // The places at the ends have the slots past the stations (see slot()).
        fun endAt(i: Int): End.Point? = when (i) {
            stationCount -> src as? End.Point
            stationCount + 1 -> dst as? End.Point
            else -> null
        }
        fun gid(i: Int) = endAt(i)?.gid ?: gidOf(i)
        fun name(i: Int) = endAt(i)?.name ?: nameOf(i)
        return js.map { j ->
            Connection(
                j.legs.map { l ->
                    when (l) {
                        is RawLeg.Walk -> Leg(
                            line = null,
                            mode = Mode.WALK,
                            direction = "",
                            from = StopTime(gid(l.from), name(l.from), null, null, time(l.start), null),
                            to = StopTime(gid(l.to), name(l.to), time(l.end), null, null, null),
                        )
                        is RawLeg.Ride -> {
                            val inst = tl.trip[l.board]
                            val ti = info[tl.tripId[inst]]
                            val a = tl.from[l.board]
                            val b = tl.to[l.exit]
                            Leg(
                                line = ti?.line,
                                mode = ti?.mode ?: Mode.OTHER,
                                direction = when {
                                    ti == null -> ""
                                    ti.dest == a -> ti.headsign
                                    else -> nameOf(ti.dest)
                                },
                                from = StopTime(gidOf(a), nameOf(a), null, null, time(tl.dep[l.board]), null),
                                to = StopTime(gidOf(b), nameOf(b), time(tl.arr[l.exit]), null, null, null),
                                offlineRef = OfflineTripRef(tl.tripId[inst], tl.tripDay[inst], tl.seqFrom[l.board], tl.seqTo[l.exit]),
                                wheelchair = ti?.access?.wheelchair,
                                bikes = ti?.access?.bikes,
                            )
                        }
                    }
                },
            )
        }
    }

    private companion object {
        const val CHANGE_S = 120
        const val MAX_WALK_M = 400.0
        const val WALK_SPEED_MPS = 1.1
        const val WALK_DETOUR = 1.3
        const val WALK_BUFFER_S = 60.0

        /** How far the planner walks from the origin to a stop, or from a stop to the destination (straight line). */
        const val END_WALK_M = 500.0

        /** How far the planner walks between a place (not a stop) and a stop: at most 1 km (the grid search's reach). */
        const val POINT_WALK_M = 1000.0

        /** At most this many stops (the nearest) at each end are walked to or from. */
        const val END_WALK_STOPS = 6

        /** The app's walking estimate (`walkMinutes` in the stop picker): × 1.3 at 80 m/min, whole minutes, at least 1. */
        fun endWalkSeconds(straightM: Double): Int = ceil(straightM.toInt() * WALK_DETOUR / 80.0).toInt().coerceAtLeast(1) * 60
        const val WINDOW_S = 10 * 3600
        const val REUSE_HORIZON_S = 5 * 3600
    }
}
