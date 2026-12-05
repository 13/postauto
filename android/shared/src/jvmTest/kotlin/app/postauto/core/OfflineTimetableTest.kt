package app.postauto.core

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import java.util.zip.ZipEntry
import okio.FileSystem
import okio.Path.Companion.toPath
import java.util.zip.ZipOutputStream

/** End-to-end on a tiny synthetic feed: import → departures/connections/trip stops. */
class OfflineTimetableTest {
    private val zipFile = File.createTempFile("gtfs", ".zip")

    @AfterEach fun cleanup() {
        zipFile.delete()
    }

    private fun feed(files: Map<String, String>) {
        ZipOutputStream(zipFile.outputStream()).use { z ->
            files.forEach { (name, body) ->
                z.putNextEntry(ZipEntry(name))
                z.write(("\uFEFF" + body.trimIndent() + "\n").toByteArray())
                z.closeEntry()
            }
        }
    }

    private fun load(): OfflineTimetable {
        val sql = openSql(":memory:")
        runBlocking { GtfsImporter(sql).import(ZipArchive.open(FileSystem.SYSTEM, zipFile.path.toPath()), "test", "now") }
        return OfflineTimetable(sql)
    }

    private val base = mapOf(
        "stops.txt" to """
            stop_id,stop_name,stop_lat,stop_lon,location_type,parent_station
            "it:1:10:0:1","Tirolo, Autostazione","46.69","11.17","",""
            "it:1:10:0:2","Tirolo, Autostazione","46.69","11.17","",""
            "it:1:20:0:1","Merano, Stazione","46.67","11.15","",""
            "it:1:30:0:1","Bolzano, Stazione","46.49","11.36","",""
        """,
        "routes.txt" to """
            route_id,agency_id,route_short_name,route_long_name,route_type
            "r221","","221","","3"
            "rN","","N1","","3"
        """,
        "calendar.txt" to """
            service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date
            "WK","1","1","1","1","1","0","0","20261201","20271211"
        """,
        "calendar_dates.txt" to """
            service_id,date,exception_type
            "WK","20261208","2"
        """,
        "trips.txt" to """
            route_id,service_id,trip_id,trip_headsign
            "r221","WK","t1","Merano Stazione"
            "r221","WK","t2","Merano Stazione"
            "rN","WK","night","Bolzano"
        """,
        "stop_times.txt" to """
            trip_id,arrival_time,departure_time,stop_id,stop_sequence,pickup_type,drop_off_type
            "t1","11:17:00","11:17:00","it:1:10:0:1","1","0","0"
            "t1","11:35:00","11:35:00","it:1:20:0:1","2","0","0"
            "t2","11:47:00","11:47:00","it:1:10:0:2","1","0","0"
            "t2","12:05:00","12:05:00","it:1:20:0:1","2","0","0"
            "night","24:10:00","24:10:00","it:1:20:0:1","1","0","0"
            "night","24:40:00","24:40:00","it:1:30:0:1","2","0","0"
        """,
    )

    @Test fun departuresFromStation() {
        feed(base)
        load().use { tt ->
            val d = tt.departures("it:1:10", LocalDateTime(2026, 12, 1, 11, 0), 5)
            assertEquals(listOf("11:17", "11:47"), d.take(2).map { it.planned.toLocalTime().toString() })
            assertEquals("221", d[0].line)
            assertEquals("Merano, Stazione", d[0].destination)
            // next working day continues the list
            assertEquals(LocalDateTime(2026, 12, 2, 11, 17), d[2].planned)
        }
    }

    @Test fun lastStopIsNotADeparture() {
        feed(base)
        load().use { tt ->
            val d = tt.departures("it:1:20", LocalDateTime(2026, 12, 1, 11, 0), 10)
            assertTrue(d.none { it.line == "221" })
        }
    }

    @Test fun holidayRemovesService() {
        feed(base)
        load().use { tt ->
            val d = tt.departures("it:1:10", LocalDateTime(2026, 12, 8, 0, 0), 1)
            assertEquals(LocalDate(2026, 12, 9), d[0].planned.toLocalDate())
        }
    }

    @Test fun afterMidnightTripOfPreviousServiceDay() {
        feed(base)
        load().use { tt ->
            // 00:05 on Wednesday: the Tuesday "night" trip leaves at 24:10 = Wed 00:10
            val d = tt.departures("it:1:20", LocalDateTime(2026, 12, 2, 0, 5), 1)
            assertEquals(LocalDateTime(2026, 12, 2, 0, 10), d[0].planned)
            assertEquals("N1", d[0].line)
        }
    }

    @Test fun directConnectionsWithArrival() {
        feed(base)
        load().use { tt ->
            val c = tt.connections("it:1:10", "it:1:20", LocalDateTime(2026, 12, 1, 11, 20), 3)
            assertEquals(LocalDateTime(2026, 12, 1, 11, 47), c[0].departure.planned)
            assertEquals(LocalDateTime(2026, 12, 1, 12, 5), c[0].arrival.planned)
            assertEquals(0, c[0].transfers)
            val stops = tt.tripStops(c[0].legs[0].offlineRef!!)
            assertEquals(listOf("Tirolo, Autostazione", "Merano, Stazione"), stops.map { it.name })
            assertEquals(listOf(46.69 to 11.17, 46.67 to 11.15), stops.map { it.lat to it.lon }, "station positions for the map")
            assertEquals(46.67 to 11.15, tt.coordOf("it:1:20"))
            assertNull(tt.coordOf("it:1:99"))
        }
    }

    @Test fun noConnectionAgainstDirection() {
        feed(base)
        load().use { tt -> assertTrue(tt.connections("it:1:20", "it:1:10", LocalDateTime(2026, 12, 1, 6, 0)).isEmpty()) }
    }

    @Test fun findTripForLiveDeparture() {
        feed(base)
        load().use { tt ->
            val ref = tt.findTrip("it:1:10", "221", Mode.BUS, LocalDateTime(2026, 12, 1, 11, 47))
            assertNotNull(ref)
            assertEquals(listOf(1, 2), tt.tripStops(ref!!).map { it.seq }) // sequences for the vehicle row
        }
    }

    @Test fun findTripStrictForRealtime() {
        feed(base)
        load().use { tt ->
            val at = LocalDateTime(2026, 12, 1, 11, 47)
            // Normal case: one same-line candidate.
            assertEquals(tt.findTrip("it:1:10", "221", Mode.BUS, at), tt.findTrip("it:1:10", "221", Mode.BUS, at, strict = true))
            assertNotNull(tt.findTrip("it:1:10", "221", Mode.BUS, at, strict = true))
            // Line mismatch: the lenient lookup takes the single bus, the strict one does not.
            assertNotNull(tt.findTrip("it:1:10", "999", Mode.BUS, at))
            assertNull(tt.findTrip("it:1:10", "999", Mode.BUS, at, strict = true))
        }
    }

    @Test fun findTripStrictRejectsTwoSameLineCandidates() {
        // t3 (also line 221, other direction) leaves the same station at the same second as t1.
        feed(
            base + mapOf(
                "trips.txt" to base["trips.txt"]!!.trimEnd() + "\n            \"r221\",\"WK\",\"t3\",\"Bolzano\"",
                "stop_times.txt" to base["stop_times.txt"]!!.trimEnd() +
                    "\n            \"t3\",\"11:17:00\",\"11:17:00\",\"it:1:10:0:2\",\"1\",\"0\",\"0\"" +
                    "\n            \"t3\",\"11:50:00\",\"11:50:00\",\"it:1:30:0:1\",\"2\",\"0\",\"0\"",
            ),
        )
        load().use { tt ->
            val at = LocalDateTime(2026, 12, 1, 11, 17)
            assertNotNull(tt.findTrip("it:1:10", "221", Mode.BUS, at)) // stop list: first one is good enough
            assertNull(tt.findTrip("it:1:10", "221", Mode.BUS, at, strict = true))
        }
    }

    @Test fun displayNameOverride() {
        feed(base)
        load().use { tt ->
            tt.displayName = { if (it == "it:1:20") "Meran, Bahnhof" else null }
            assertEquals("Meran, Bahnhof", tt.departures("it:1:10", LocalDateTime(2026, 12, 1, 11, 0), 1)[0].destination)
            assertEquals(LocalDate(2026, 12, 1), tt.validFrom)
        }
    }

    @Test fun nearbyOnlyServedStations() {
        feed(base)
        load().use { tt ->
            // Bolzano (it:1:30) is only served by the night bus as an arrival (last stop): no departures.
            val all = tt.nearby(46.69, 11.17, limit = 5, maxMeters = 100_000)
            val served = tt.nearby(46.69, 11.17, limit = 5, maxMeters = 100_000, servedFrom = LocalDateTime(2026, 12, 1, 10, 0))
            assertEquals(listOf("it:1:10", "it:1:20", "it:1:30"), all.map { it.stationId })
            assertEquals(listOf("it:1:10", "it:1:20"), served.map { it.stationId })
        }
    }

    private fun refOf(tt: OfflineTimetable) =
        tt.departures("it:1:10", LocalDateTime(2026, 12, 1, 11, 0), 1)[0].offlineRef!!

    @Test fun keepsGtfsIds() {
        feed(base)
        load().use { tt ->
            val ref = refOf(tt)
            assertTrue(tt.hasRealtimeIds)
            assertEquals("t1", tt.tripGid(ref))
            assertEquals("r221", tt.routeGidOfTrip(ref))
            assertEquals("221", tt.routeShortByGid("r221"))
        }
    }

    @Test fun tripStationsWholeTrip() {
        feed(base)
        load().use { tt ->
            val ref = tt.findTrip("it:1:20", "221", Mode.BUS, LocalDateTime(2026, 12, 1, 11, 35))!!.copy(fromSeq = 2)
            assertEquals(listOf(1, 2), tt.tripStations(ref).map { it.seq })
            assertEquals(LocalDateTime(2026, 12, 1, 11, 17), tt.tripStations(ref)[0].planned)
        }
    }

    @Test fun oldDatabaseWithoutIds() {
        feed(base)
        val sql = openSql(":memory:")
        runBlocking { GtfsImporter(sql).import(ZipArchive.open(FileSystem.SYSTEM, zipFile.path.toPath()), "test", "now") }
        sql.execute("DELETE FROM meta WHERE key='rt_ids'")
        OfflineTimetable(sql).use { tt ->
            val ref = refOf(tt)
            assertFalse(tt.hasRealtimeIds)
            assertNull(tt.tripGid(ref))
            assertNull(tt.routeShortByGid("r221"))
            assertEquals(2, tt.departures("it:1:10", LocalDateTime(2026, 12, 1, 11, 0), 2).size)
        }
    }

    private fun stationCoords(): Pair<Double, Double> {
        val sql = openSql(":memory:")
        runBlocking { GtfsImporter(sql).import(ZipArchive.open(FileSystem.SYSTEM, zipFile.path.toPath()), "test", "now") }
        return sql.query("SELECT lat, lon FROM station WHERE gid = 'it:1:10'") { it.double(0) to it.double(1) }.single()
    }

    @Test fun blankCoordinatesIgnoredInStationAverage() {
        feed(base + ("stops.txt" to """
            stop_id,stop_name,stop_lat,stop_lon,location_type,parent_station
            "it:1:10:0:1","Tirolo, Autostazione","46.69","11.17","",""
            "it:1:10:0:2","Tirolo, Autostazione","","","",""
            "it:1:20:0:1","Merano, Stazione","46.67","11.15","",""
            "it:1:30:0:1","Bolzano, Stazione","46.49","11.36","",""
        """))
        val (la, lo) = stationCoords()
        assertEquals(46.69, la, 1e-9)
        assertEquals(11.17, lo, 1e-9)
    }

    @Test fun paddedIntegersImport() {
        feed(base + ("stop_times.txt" to """
            trip_id,arrival_time,departure_time,stop_id,stop_sequence,pickup_type,drop_off_type
            "t1","11:17:00","11:17:00","it:1:10:0:1"," 1 ","0","0"
            "t1","11:35:00","11:35:00","it:1:20:0:1"," 2","0","0"
        """))
        load().use { tt ->
            val ref = tt.departures("it:1:10", LocalDateTime(2026, 12, 1, 11, 0), 1)[0].offlineRef!!
            assertEquals(2, tt.tripStations(ref).size)
        }
    }

    @Test fun routeShortByGidIsBound() {
        feed(base)
        load().use { tt ->
            assertNull(tt.routeShortByGid("x' OR '1'='1"))
            assertEquals("221", tt.routeShortByGid("r221"))
        }
    }

    /** t1 accessible with bikes, t2 not accessible (bikes unknown), the night trip unknown. */
    private val withAccess = base + ("trips.txt" to """
        route_id,service_id,trip_id,trip_headsign,wheelchair_accessible,bikes_allowed
        "r221","WK","t1","Merano Stazione","1","1"
        "r221","WK","t2","Merano Stazione","2",""
        "rN","WK","night","Bolzano","0","2"
    """)

    @Test fun importerStoresTripAccess() {
        feed(withAccess)
        val sql = openSql(":memory:")
        runBlocking { GtfsImporter(sql).import(ZipArchive.open(FileSystem.SYSTEM, zipFile.path.toPath()), "test", "now") }
        val stored = sql.query("SELECT gid, access FROM trip ORDER BY gid") { it.str(0) to it.int(1) }
        assertEquals(listOf("night" to (0 or (2 shl 2)), "t1" to (1 or (1 shl 2)), "t2" to 2), stored)
        sql.close()
    }

    @Test fun tripAccessCodec() {
        assertEquals(TripAccess(true, false), TripAccess.decode(TripAccess.encode(" 1 ", "2")))
        assertEquals(TripAccess.UNKNOWN, TripAccess.decode(TripAccess.encode("", "0")))
        assertEquals(TripAccess.UNKNOWN, TripAccess.decode(TripAccess.encode("x", "3")))
        assertEquals(TripAccess.UNKNOWN, TripAccess.decode(null))
    }

    @Test fun queriesReturnTripAccess() {
        feed(withAccess)
        load().use { tt ->
            assertTrue(tt.hasTripAccess)
            val d = tt.departures("it:1:10", LocalDateTime(2026, 12, 1, 11, 0), 2)
            assertEquals(listOf(true to true, false to null), d.map { it.wheelchair to it.bikes })
            val night = tt.departures("it:1:20", LocalDateTime(2026, 12, 2, 0, 5), 1).single()
            assertEquals(null to false, night.wheelchair to night.bikes)
            // Direct connections and the planner's journeys carry it on their legs.
            val c = tt.connections("it:1:10", "it:1:20", LocalDateTime(2026, 12, 1, 11, 0), 2)
            assertEquals(listOf(true to true, false to null), c.map { it.legs.single().let { l -> l.wheelchair to l.bikes } })
            assertEquals(TripAccess(true, true), tt.access(d[0].offlineRef!!))
        }
    }

    @Test fun feedWithoutAccessColumnsIsUnknown() {
        feed(base)
        load().use { tt ->
            assertTrue(tt.hasTripAccess)
            val d = tt.departures("it:1:10", LocalDateTime(2026, 12, 1, 11, 0), 1).single()
            assertEquals(null to null, d.wheelchair to d.bikes)
        }
    }

    @Test fun oldDatabaseWithoutAccessColumn() {
        feed(withAccess)
        val sql = openSql(":memory:")
        runBlocking { GtfsImporter(sql).import(ZipArchive.open(FileSystem.SYSTEM, zipFile.path.toPath()), "test", "now") }
        sql.execute("ALTER TABLE trip DROP COLUMN access")
        OfflineTimetable(sql).use { tt ->
            assertFalse(tt.hasTripAccess)
            val d = tt.departures("it:1:10", LocalDateTime(2026, 12, 1, 11, 0), 2)
            assertEquals(2, d.size)
            assertTrue(d.all { it.wheelchair == null && it.bikes == null })
            val c = tt.connections("it:1:10", "it:1:20", LocalDateTime(2026, 12, 1, 11, 0), 2)
            assertEquals(2, c.size)
            assertTrue(c.all { it.legs.single().wheelchair == null })
            assertEquals(TripAccess.UNKNOWN, tt.access(d[0].offlineRef!!))
        }
    }
}
