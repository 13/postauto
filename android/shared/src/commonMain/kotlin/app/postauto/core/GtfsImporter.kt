package app.postauto.core

import androidx.sqlite.SQLiteException
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.Source
import okio.buffer
import okio.use

/** The downloaded feed is unusable; the existing timetable must be kept. */
open class FeedRejected(message: String) : Exception(message)

/**
 * Imports a GTFS zip into a compact SQLite schema (integer ids). Shapes are kept simplified and deduplicated as
 * encoded polylines ([ShapeCollector], [ShapeCodec]); the full STA feed ends up at roughly 75 MB.
 */
class GtfsImporter(private val sql: Sql, private val progress: (Float) -> Unit = {}) {

    companion object {
        const val SCHEMA_VERSION = "1"

        val SCHEMA = listOf(
            "CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)",
            "CREATE TABLE station(id INTEGER PRIMARY KEY, gid TEXT NOT NULL, name TEXT, lat REAL, lon REAL)",
            "CREATE TABLE route(id INTEGER PRIMARY KEY, short TEXT, type INTEGER, gid TEXT)",
            // access: wheelchair_accessible and bikes_allowed packed by [TripAccess.encode]; missing in databases from before.
            // shape: id in the shape table (null without one); missing in databases from before (see meta "shapes").
            "CREATE TABLE trip(id INTEGER PRIMARY KEY, route INTEGER, service INTEGER, headsign TEXT, dest INTEGER, last_seq INTEGER, gid TEXT, access INTEGER, shape INTEGER)",
            "CREATE TABLE service(id INTEGER PRIMARY KEY, days INTEGER, start INTEGER, end_ INTEGER)",
            "CREATE TABLE service_date(service INTEGER, date INTEGER, type INTEGER)",
            // flags: 1 = no pickup, 2 = no drop-off
            "CREATE TABLE st(trip INTEGER, seq INTEGER, station INTEGER, arr INTEGER, dep INTEGER, flags INTEGER)",
            // pts: the trip's way as a [ShapeCodec] polyline, simplified to SHAPE_TOLERANCE_METERS.
            "CREATE TABLE shape(id INTEGER PRIMARY KEY, pts BLOB)",
        )

        /** Format of the shape table; a database without this meta value has no shapes and is re-imported (see TimetableStore). */
        const val SHAPES_VERSION = "1"
        val INDEXES = listOf(
            "CREATE INDEX st_station_dep ON st(station, dep)",
            "CREATE INDEX st_trip_seq ON st(trip, seq)",
            "CREATE INDEX service_date_date ON service_date(date)",
        )

        /** Rows of st per INSERT: 6 values each, within SQLite's old limit of 999 variables (Android 8). */
        private const val ST_BATCH = 166

        /** Files and columns without which the feed is unusable (calendar.txt is optional in GTFS). */
        val REQUIRED: Map<String, List<String>> = mapOf(
            "stops.txt" to listOf("stop_id", "stop_name"),
            "routes.txt" to listOf("route_id"),
            "trips.txt" to listOf("route_id", "service_id", "trip_id"),
            "stop_times.txt" to listOf("trip_id", "stop_id", "stop_sequence"),
        )

        /** Files where at least one of the listed columns must be present (a stop_times without times is useless). */
        val REQUIRED_ANY: Map<String, List<String>> = mapOf(
            "stop_times.txt" to listOf("arrival_time", "departure_time"),
        )
    }

    private class StationAcc(val id: Int, var name: String, var lat: Double, var lon: Double, var n: Int)

    /**
     * Throws [FeedRejected] for any problem with the feed's content; other exceptions are local failures. Blocking work
     * (call on an I/O dispatcher); shapes.txt is read on [IO] meanwhile.
     */
    suspend fun import(zip: ZipArchive, sourceUrl: String, importedAt: String) {
        var file = ""
        try {
            importInto(zip, sourceUrl, importedAt) { file = it }
        } catch (e: NumberFormatException) {
            throw FeedRejected("$file: bad number: ${e.message}")
        } catch (e: SQLiteException) {
            if (e.message?.contains("constraint", ignoreCase = true) == true) throw FeedRejected("$file: ${e.message}")
            throw e
        }
    }

    private suspend fun importInto(zip: ZipArchive, sourceUrl: String, importedAt: String, inFile: (String) -> Unit) = coroutineScope {
        fun open(name: String): BufferedSource? = zip.read(name).also { inFile(name) }

        for ((file, columns) in REQUIRED) {
            val src = zip.read(file) ?: throw FeedRejected("$file: file missing")
            val r = src.use { CsvReader(it) }
            columns.firstOrNull { !r.has(it) }?.let { throw FeedRejected("$file: missing column $it") }
            REQUIRED_ANY[file]?.let { any -> if (any.none(r::has)) throw FeedRejected("$file: missing column ${any.first()} or ${any.last()}") }
        }

        SCHEMA.forEach(sql::execute)
        progress(0.01f)

        // ---- stops -> stations
        val stations = LinkedHashMap<String, StationAcc>()
        val stopToStation = HashMap<String, Int>()
        open("stops.txt")?.use { input ->
            val r = CsvReader(input)
            val cId = r.col("stop_id")
            val cName = r.col("stop_name")
            val cLat = r.col("stop_lat")
            val cLon = r.col("stop_lon")
            r.forEach { row ->
                val gid = row.at(cId)
                val sGid = stationOf(gid)
                val name = row.at(cName)
                val lat = row.at(cLat).trim().toDoubleOrNull() ?: 0.0
                val lon = row.at(cLon).trim().toDoubleOrNull() ?: 0.0
                val acc = stations.getOrPut(sGid) { StationAcc(stations.size + 1, name, 0.0, 0.0, 0) }
                if (name.isNotBlank() && (acc.name.isBlank() || name.length < acc.name.length)) acc.name = name
                if (lat != 0.0 && lon != 0.0) {
                    acc.lat += lat
                    acc.lon += lon
                    acc.n++
                }
                stopToStation[gid] = acc.id
            }
        }
        progress(0.04f)

        // ---- routes
        val routes = HashMap<String, Int>()
        val routeRows = ArrayList<Array<Any>>()
        open("routes.txt")?.use { input ->
            val r = CsvReader(input)
            val cId = r.col("route_id")
            val cShort = r.col("route_short_name")
            val cLong = r.col("route_long_name")
            val cType = r.col("route_type")
            r.forEach { row ->
                val id = routes.size + 1
                if (routes.put(row.at(cId), id) != null) throw FeedRejected("routes.txt: duplicate route_id ${row.at(cId)}")
                val short = row.at(cShort).ifBlank { row.at(cLong) }
                routeRows += arrayOf(id, short, row.at(cType).trim().toIntOrNull() ?: 3, row.at(cId))
            }
        }

        // ---- services
        val services = HashMap<String, Int>()
        fun svc(gid: String) = services.getOrPut(gid) { services.size + 1 }
        val weekly = ArrayList<IntArray>() // id, days, start, end
        open("calendar.txt")?.use { input ->
            val r = CsvReader(input)
            val days = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday").map(r::col)
            val cId = r.col("service_id")
            val cStart = r.col("start_date")
            val cEnd = r.col("end_date")
            val seen = HashSet<String>()
            r.forEach { row ->
                if (!seen.add(row.at(cId))) throw FeedRejected("calendar.txt: duplicate service_id ${row.at(cId)}")
                var mask = 0
                days.forEachIndexed { i, c -> if (row.at(c) == "1") mask = mask or (1 shl i) }
                weekly += intArrayOf(svc(row.at(cId)), mask, row.at(cStart).trim().toInt(), row.at(cEnd).trim().toInt())
            }
        }
        val exceptions = ArrayList<IntArray>() // service, date, type
        open("calendar_dates.txt")?.use { input ->
            val r = CsvReader(input)
            val cId = r.col("service_id")
            val cDate = r.col("date")
            val cType = r.col("exception_type")
            r.forEach { row -> exceptions += intArrayOf(svc(row.at(cId)), row.at(cDate).trim().toInt(), row.at(cType).trim().toInt()) }
        }

        // ---- trips (kept in memory until stop_times tell us dest + last_seq)
        val trips = HashMap<String, Int>()
        val tripRoute = ArrayList<Int>()
        val tripService = ArrayList<Int>()
        val tripHeadsign = ArrayList<String>()
        val tripGid = ArrayList<String>()
        val tripAccess = ArrayList<Int>()
        val tripShape = ArrayList<String>()
        open("trips.txt")?.use { input ->
            val r = CsvReader(input)
            val cId = r.col("trip_id")
            val cRoute = r.col("route_id")
            val cSvc = r.col("service_id")
            val cHead = r.col("trip_headsign")
            val cWheelchair = r.col("wheelchair_accessible")
            val cBikes = r.col("bikes_allowed")
            val cShape = r.col("shape_id")
            r.forEach { row ->
                if (trips.put(row.at(cId), trips.size + 1) != null) throw FeedRejected("trips.txt: duplicate trip_id ${row.at(cId)}")
                tripRoute += routes[row.at(cRoute)] ?: 0
                tripService += svc(row.at(cSvc))
                tripHeadsign += row.at(cHead)
                tripGid += row.at(cId)
                tripAccess += TripAccess.encode(row.at(cWheelchair), row.at(cBikes))
                tripShape += row.at(cShape)
            }
        }
        progress(0.08f)

        val lastSeq = IntArray(trips.size + 1) { -1 }
        val lastStation = IntArray(trips.size + 1)

        // stop_times.txt (SQLite inserts) and shapes.txt (inflating and simplifying 600 MB of points) are the bulk and
        // independent: the shapes are read on another thread meanwhile, so the import takes the longer of the two, not
        // their sum. Progress is the share of both files read so far.
        val stTotal = (zip.size("stop_times.txt") ?: error("GTFS without stop_times.txt")).coerceAtLeast(1)
        val shapesSize = zip.size("shapes.txt")
        val reader = SharedProgress(stTotal + (shapesSize ?: 0)) { progress(0.08f + 0.77f * it) }
        val shapesJob = async(IO) {
            val shapes = ShapeCollector(tripShape.filter { it.isNotEmpty() }.toSet())
            if (shapesSize != null) {
                // Inflated on another thread while this one parses: the two took about as long as stop_times.txt each.
                val counting = CountingSource(readAhead(zip.read("shapes.txt")!!))
                var counted = 0L
                counting.buffer().use { input ->
                    shapes.read(input) {
                        ensureActive()
                        reader.add(counting.count - counted)
                        counted = counting.count
                    }
                }
            }
            shapes
        }

        // ---- stop_times (the bulk)
        var stRows = 0L
        inFile("stop_times.txt")
        // Ids looked up by their bytes (no String per row); rows come grouped by trip, so a trip id is only decoded
        // when it changes.
        val stopBytes = ByteKeyMap(stopToStation.size).apply { stopToStation.forEach { (gid, id) -> put(gid, id) } }
        sql.transaction {
            // Several rows per statement: one statement per row was half of the time spent in SQLite on a phone.
            val rows = arrayOfNulls<Any>(ST_BATCH * 6)
            var k = 0
            sql.prepare("INSERT INTO st VALUES " + List(ST_BATCH) { "(?,?,?,?,?,?)" }.joinToString(",")).use { ins ->
                val counting = CountingSource(zip.read("stop_times.txt")!!)
                var counted = 0L
                counting.buffer().use { input ->
                    val r = CsvBytes(input)
                    val cTrip = r.col("trip_id")
                    val cSeq = r.col("stop_sequence")
                    val cStop = r.col("stop_id")
                    val cArr = r.col("arrival_time")
                    val cDep = r.col("departure_time")
                    val cPick = r.col("pickup_type")
                    val cDrop = r.col("drop_off_type")
                    var n = 0
                    var lastTripBytes = ByteArray(64)
                    var lastTripLen = -1
                    var lastTrip = 0
                    while (r.next()) {
                        if (!r.sameAs(cTrip, lastTripBytes, lastTripLen)) {
                            lastTripBytes = r.copy(cTrip, lastTripBytes)
                            lastTripLen = r.length(cTrip)
                            lastTrip = trips[r.string(cTrip)] ?: 0
                        }
                        val trip = lastTrip
                        if (trip == 0) continue
                        val station = r.lookup(cStop, stopBytes)
                        if (station < 0) continue
                        val seq = r.int(cSeq)
                        val arr = r.gtfsTime(cArr).takeIf { it != NO_TIME }
                        val dep = r.gtfsTime(cDep).takeIf { it != NO_TIME }
                        var flags = 0
                        if (r.isChar(cPick, '1')) flags = flags or 1
                        if (r.isChar(cDrop, '1')) flags = flags or 2
                        rows[k++] = trip
                        rows[k++] = seq
                        rows[k++] = station
                        rows[k++] = arr ?: dep
                        rows[k++] = dep ?: arr
                        rows[k++] = flags
                        if (k == rows.size) {
                            ins.exec(*rows)
                            k = 0
                        }
                        if (seq > lastSeq[trip]) {
                            lastSeq[trip] = seq
                            lastStation[trip] = station
                        }
                        stRows++
                        if (++n % 20000 == 0) {
                            ensureActive() // the shapes failed: stop here too
                            reader.add(counting.count - counted)
                            counted = counting.count
                        }
                    }
                }
            }
            if (k > 0) {
                sql.prepare("INSERT INTO st VALUES " + List(k / 6) { "(?,?,?,?,?,?)" }.joinToString(",")).use { it.exec(*rows.copyOf(k)) }
            }
        }
        inFile("shapes.txt")
        val shapes = shapesJob.await()
        progress(0.85f)

        sql.transaction {
            // Only geometries some trip uses, numbered from 1.
            val shapeIds = HashMap<Int, Int>()
            sql.prepare("INSERT INTO shape VALUES(?,?)").use { ins ->
                shapes.shapeIndex.values.distinct().sorted().forEach { g ->
                    val id = shapeIds.size + 1
                    shapeIds[g] = id
                    ins.exec(id, shapes.geometries[g])
                }
            }
            sql.prepare("INSERT INTO trip VALUES(?,?,?,?,?,?,?,?,?)").use { ins ->
                for (i in 1..trips.size) {
                    val shape = shapes.shapeIndex[tripShape[i - 1]]?.let { shapeIds[it] }
                    ins.exec(i, tripRoute[i - 1], tripService[i - 1], tripHeadsign[i - 1], lastStation[i], lastSeq[i], tripGid[i - 1], tripAccess[i - 1], shape)
                }
            }
            sql.prepare("INSERT INTO station VALUES(?,?,?,?,?)").use { ins ->
                for ((gid, a) in stations) ins.exec(a.id, gid, a.name, if (a.n > 0) a.lat / a.n else 0.0, if (a.n > 0) a.lon / a.n else 0.0)
            }
            sql.prepare("INSERT INTO route VALUES(?,?,?,?)").use { ins ->
                routeRows.forEach { ins.exec(it[0], it[1], it[2], it[3]) }
            }
            sql.prepare("INSERT INTO service VALUES(?,?,?,?)").use { ins ->
                weekly.forEach { ins.exec(it[0], it[1], it[2], it[3]) }
            }
            sql.prepare("INSERT INTO service_date VALUES(?,?,?)").use { ins ->
                exceptions.forEach { ins.exec(it[0], it[1], it[2]) }
            }
            val from = (weekly.map { it[2] } + exceptions.filter { it[2] == 1 }.map { it[1] }).minOrNull() ?: 0
            val to = (weekly.map { it[3] } + exceptions.filter { it[2] == 1 }.map { it[1] }).maxOrNull() ?: 0
            sql.prepare("INSERT INTO meta VALUES(?,?)").use { ins ->
                ins.exec("schema", SCHEMA_VERSION)
                ins.exec("source", sourceUrl)
                ins.exec("imported_at", importedAt)
                ins.exec("valid_from", from.toString())
                ins.exec("valid_to", to.toString())
                ins.exec("stations", stations.size.toString())
                ins.exec("trips", trips.size.toString())
                ins.exec("st_rows", stRows.toString())
                // GTFS trip/route ids are kept (realtime feeds refer to them); databases without this lack the gid columns.
                ins.exec("rt_ids", "1")
                ins.exec("shapes", SHAPES_VERSION)
                ins.exec("shape_count", shapeIds.size.toString())
            }
        }
        progress(0.86f)
        // Room for the index sort (64 MB of native memory, not heap, for this connection only): with SQLite's default
        // 2 MB cache, building st's two indexes took 5.1 s on a Galaxy A34, with this 3.7 s.
        sql.execute("PRAGMA cache_size=-65536")
        sql.execute("PRAGMA temp_store=MEMORY")
        INDEXES.forEachIndexed { i, ddl ->
            sql.execute(ddl)
            progress(0.86f + 0.13f * (i + 1) / INDEXES.size)
        }
        sql.execute("ANALYZE")
        progress(1f)
    }
}

/** Sums bytes read by several threads into one rising fraction of [total]. */
private class SharedProgress(private val total: Long, private val report: (Float) -> Unit) {
    private val lock = reentrantLock()
    private var done = 0L

    fun add(bytes: Long) = lock.withLock {
        done += bytes
        report((done.toFloat() / total.coerceAtLeast(1)).coerceAtMost(1f))
    }
}

private class CountingSource(source: Source) : ForwardingSource(source) {
    var count = 0L
        private set

    override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).also { if (it > 0) count += it }
}
