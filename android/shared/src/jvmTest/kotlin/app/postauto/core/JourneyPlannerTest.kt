package app.postauto.core

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlinx.datetime.LocalDateTime
import java.util.zip.ZipEntry
import okio.FileSystem
import okio.Path.Companion.toPath
import java.util.zip.ZipOutputStream

/** Offline journeys with changes on a small synthetic network. Tue 1 Dec 2026 is a weekday. */
class JourneyPlannerTest {
    private val zipFile = File.createTempFile("gtfs", ".zip")

    @AfterEach fun cleanup() {
        zipFile.delete()
    }

    // A — B — C on one line, B' is 150 m from B, D is far away. Trains run B' → C. E is 445 m from C and F 467 m
    // from A (beyond the 400 m change walk, within the 500 m walk at either end); G is 612 m from C (too far).
    private val stops = """
        stop_id,stop_name,stop_lat,stop_lon
        "it:1:1:0:1","A","46.000","11.000"
        "it:1:2:0:1","B","46.100","11.000"
        "it:1:3:0:1","B2","46.10135","11.000"
        "it:1:4:0:1","C","46.300","11.000"
        "it:1:5:0:1","D","46.900","11.900"
        "it:1:6:0:1","E","46.304","11.000"
        "it:1:7:0:1","F","45.9958","11.000"
        "it:1:8:0:1","G","46.3055","11.000"
    """

    private fun load(trips: List<Pair<String, String>>, stopTimes: String): OfflineTimetable {
        val files = mapOf(
            "stops.txt" to stops,
            "routes.txt" to """
                route_id,agency_id,route_short_name,route_long_name,route_type
                "bus","","100","","3"
                "fast","","200","","3"
                "rail","","R","","2"
            """,
            "calendar.txt" to """
                service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date
                "WK","1","1","1","1","1","1","1","20261101","20271211"
            """,
            "trips.txt" to "route_id,service_id,trip_id,trip_headsign\n" +
                trips.joinToString("\n") { (id, route) -> "\"$route\",\"WK\",\"$id\",\"\"" },
            "stop_times.txt" to "trip_id,arrival_time,departure_time,stop_id,stop_sequence,pickup_type,drop_off_type\n" +
                stopTimes.trimIndent(),
        )
        ZipOutputStream(zipFile.outputStream()).use { z ->
            files.forEach { (name, body) ->
                z.putNextEntry(ZipEntry(name))
                z.write((body.trimIndent() + "\n").toByteArray())
                z.closeEntry()
            }
        }
        val sql = openSql(":memory:")
        runBlocking { GtfsImporter(sql).import(ZipArchive.open(FileSystem.SYSTEM, zipFile.path.toPath()), "test", "now") }
        return OfflineTimetable(sql)
    }

    private val at = LocalDateTime(2026, 12, 1, 9, 0)
    private fun hm(c: Connection) =
        "${c.departure.planned!!.toLocalTime()}-${c.arrival.planned!!.toLocalTime()}/${c.legs.joinToString("+") { it.line ?: "walk" }}"

    @Test fun changeAtSharedStop() {
        load(
            listOf("b1" to "bus", "f1" to "fast"),
            """
            "b1","10:00:00","10:00:00","it:1:1:0:1","1","0","0"
            "b1","10:20:00","10:20:00","it:1:2:0:1","2","0","0"
            "f1","10:25:00","10:25:00","it:1:2:0:1","1","0","0"
            "f1","10:50:00","10:50:00","it:1:4:0:1","2","0","0"
            """,
        ).use { tt ->
            val c = tt.connections("it:1:1", "it:1:4", at, 5)
            assertEquals(listOf("10:00-10:50/100+200"), c.map(::hm))
            assertEquals(1, c[0].transfers)
            assertEquals("B", c[0].legs[0].to.name)
            // the trip refs work for the details view
            assertEquals(2, tt.tripStops(c[0].legs[1].offlineRef!!).size)
        }
    }

    @Test fun respectsChangeTime() {
        load(
            listOf("b1" to "bus", "f1" to "fast", "f2" to "fast"),
            """
            "b1","10:00:00","10:00:00","it:1:1:0:1","1","0","0"
            "b1","10:20:00","10:20:00","it:1:2:0:1","2","0","0"
            "f1","10:21:00","10:21:00","it:1:2:0:1","1","0","0"
            "f1","10:45:00","10:45:00","it:1:4:0:1","2","0","0"
            "f2","10:55:00","10:55:00","it:1:2:0:1","1","0","0"
            "f2","11:20:00","11:20:00","it:1:4:0:1","2","0","0"
            """,
        ).use { tt ->
            assertEquals(listOf("10:00-11:20/100+200"), tt.connections("it:1:1", "it:1:4", at, 5).map(::hm))
        }
    }

    @Test fun leavesAsLateAsPossibleForTheSameArrival() {
        load(
            listOf("b1" to "bus", "b2" to "bus", "f1" to "fast"),
            """
            "b1","09:30:00","09:30:00","it:1:1:0:1","1","0","0"
            "b1","09:50:00","09:50:00","it:1:2:0:1","2","0","0"
            "b2","10:00:00","10:00:00","it:1:1:0:1","1","0","0"
            "b2","10:20:00","10:20:00","it:1:2:0:1","2","0","0"
            "f1","10:25:00","10:25:00","it:1:2:0:1","1","0","0"
            "f1","10:50:00","10:50:00","it:1:4:0:1","2","0","0"
            """,
        ).use { tt ->
            assertEquals(listOf("10:00-10:50/100+200"), tt.connections("it:1:1", "it:1:4", at, 5).map(::hm))
        }
    }

    @Test fun walksToANearbyStop() {
        load(
            listOf("b1" to "bus", "r1" to "rail"),
            """
            "b1","10:00:00","10:00:00","it:1:1:0:1","1","0","0"
            "b1","10:20:00","10:20:00","it:1:2:0:1","2","0","0"
            "r1","10:26:00","10:26:00","it:1:3:0:1","1","0","0"
            "r1","10:50:00","10:50:00","it:1:4:0:1","2","0","0"
            """,
        ).use { tt ->
            val c = tt.connections("it:1:1", "it:1:4", at, 5)
            assertEquals(listOf("10:00-10:50/100+walk+R"), c.map(::hm))
            assertEquals(Mode.WALK, c[0].legs[1].mode)
            assertEquals(1, c[0].transfers)
        }
    }

    /** Dorf Tirol → Meran Theaterplatz: the bus to a stop near the destination and a walk, not another bus. */
    @Test fun walksFromAStopNearTheDestination() {
        load(
            listOf("b1" to "bus", "f1" to "fast"),
            """
            "b1","10:00:00","10:00:00","it:1:1:0:1","1","0","0"
            "b1","10:20:00","10:20:00","it:1:2:0:1","2","0","0"
            "b1","10:40:00","10:40:00","it:1:4:0:1","3","0","0"
            "f1","10:45:00","10:45:00","it:1:4:0:1","1","0","0"
            "f1","10:55:00","10:55:00","it:1:6:0:1","2","0","0"
            """,
        ).use { tt ->
            val c = tt.connections("it:1:1", "it:1:6", at, 5)
            // 445 m straight: × 1.3 at 80 m/min = 7.2 → 8 min, before the 10:55 bus.
            assertEquals("10:00-10:48/100+walk", hm(c.first()))
            val walk = c.first().legs.last()
            assertEquals(Mode.WALK, walk.mode)
            assertEquals("C", walk.from.name)
            assertEquals("E", walk.to.name)
            assertEquals(0, c.first().transfers, "a walk at the end is not a change")
            assertTrue(c.none { it.legs.size == 2 && it.legs.all { l -> l.mode != Mode.WALK } }, "the slower change is dominated: ${c.map(::hm)}")
        }
    }

    @Test fun walksToAStopNearTheOrigin() {
        load(
            listOf("b1" to "bus"),
            """
            "b1","10:00:00","10:00:00","it:1:1:0:1","1","0","0"
            "b1","10:20:00","10:20:00","it:1:2:0:1","2","0","0"
            """,
        ).use { tt ->
            val c = tt.connections("it:1:7", "it:1:2", at, 5)
            // 467 m straight → 8 min: leave F at 9:52 for the 10:00 bus at A.
            assertEquals(listOf("09:52-10:20/walk+100"), c.map(::hm))
            assertEquals(0, c[0].transfers)
        }
    }

    @Test fun noWalkFromFurtherThan500m() {
        load(
            listOf("b1" to "bus"),
            """
            "b1","10:00:00","10:00:00","it:1:1:0:1","1","0","0"
            "b1","10:40:00","10:40:00","it:1:4:0:1","2","0","0"
            """,
        ).use { tt ->
            assertEquals(emptyList<String>(), tt.connections("it:1:1", "it:1:8", at, 5).map(::hm))
        }
    }

    private fun place(id: String, lat: Double, lon: Double) =
        Station(id, "Place $id", kind = PlaceKind.ADDRESS, lat = lat, lon = lon)

    private val busAtoC = """
        "b1","10:00:00","10:00:00","it:1:1:0:1","1","0","0"
        "b1","10:20:00","10:20:00","it:1:2:0:1","2","0","0"
        "b1","10:40:00","10:40:00","it:1:4:0:1","3","0","0"
    """
    private val stopA = Station("it:1:1", "A")
    private val stopC = Station("it:1:4", "C")

    /** An address is not a stop: the timetable rides to the stop nearest to it and walks the rest, also beyond 500 m. */
    @Test fun walksToAPlaceFromTheNearestStop() {
        load(listOf("b1" to "bus"), busAtoC).use { tt ->
            // At G's position: 612 m from C, × 1.3 at 80 m/min = 9.9 → 10 min.
            val home = place("addr:1", 46.3055, 11.0)
            val c = tt.connections(stopA, home, at, 5)
            assertEquals(listOf("10:00-10:50/100+walk"), c.map(::hm))
            val walk = c[0].legs.last()
            assertEquals(Mode.WALK, walk.mode)
            assertEquals("C", walk.from.name)
            assertEquals("Place addr:1", walk.to.name)
            assertEquals("addr:1", walk.to.stationId)
            assertEquals(0, c[0].transfers)
        }
    }

    @Test fun walksFromAPlaceToTheNearestStop() {
        load(listOf("b1" to "bus"), busAtoC).use { tt ->
            // 467 m south of A (F's position) → 8 min: leave at 9:52 for the 10:00 bus.
            val c = tt.connections(place("addr:2", 45.9958, 11.0), stopC, at, 5)
            assertEquals(listOf("09:52-10:40/walk+100"), c.map(::hm))
            assertEquals("Place addr:2", c[0].legs.first().from.name)
            assertEquals("addr:2", c[0].legs.first().from.stationId)
        }
    }

    @Test fun placeToPlace() {
        load(listOf("b1" to "bus"), busAtoC).use { tt ->
            val c = tt.connections(place("addr:2", 45.9958, 11.0), place("addr:1", 46.3055, 11.0), at, 5)
            assertEquals(listOf("09:52-10:50/walk+100+walk"), c.map(::hm))
        }
    }

    /** No stop within a kilometre (or no position): nothing offline, the app then needs live data. */
    @Test fun noRouteToAPlaceFarFromAnyStop() {
        load(listOf("b1" to "bus"), busAtoC).use { tt ->
            assertEquals(emptyList<String>(), tt.connections(stopA, place("addr:3", 46.32, 11.0), at, 5).map(::hm)) // 2.2 km from C
            assertEquals(emptyList<String>(), tt.connections(stopA, Station("addr:4", "No position", kind = PlaceKind.POI), at, 5).map(::hm))
        }
    }

    @Test fun arriveByAtAPlace() {
        load(listOf("b1" to "bus"), busAtoC).use { tt ->
            val c = tt.connectionsArrivingBy(stopA, place("addr:1", 46.3055, 11.0), LocalDateTime(2026, 12, 1, 11, 0), 5)
            assertEquals(listOf("10:00-10:50/100+walk"), c.map(::hm))
        }
    }

    /** A bus that reaches the destination as early as the walk from its previous stop: stay on the bus. */
    @Test fun ridesOnRatherThanWalkingForTheSameArrival() {
        load(
            listOf("b1" to "bus"),
            """
            "b1","10:00:00","10:00:00","it:1:1:0:1","1","0","0"
            "b1","10:20:00","10:20:00","it:1:2:0:1","2","0","0"
            "b1","10:23:00","10:23:00","it:1:3:0:1","3","0","0"
            """,
        ).use { tt ->
            // B → B2 is 150 m: a 3 min walk, arriving 10:23 like the bus.
            assertEquals("10:00-10:23/100", hm(tt.connections("it:1:1", "it:1:3", at, 5).first()))
        }
    }

    @Test fun keepsDirectTripNextToFasterChange() {
        load(
            listOf("b1" to "bus", "f1" to "fast", "d1" to "bus"),
            """
            "b1","10:00:00","10:00:00","it:1:1:0:1","1","0","0"
            "b1","10:20:00","10:20:00","it:1:2:0:1","2","0","0"
            "f1","10:25:00","10:25:00","it:1:2:0:1","1","0","0"
            "f1","10:50:00","10:50:00","it:1:4:0:1","2","0","0"
            "d1","10:00:00","10:00:00","it:1:1:0:1","1","0","0"
            "d1","10:20:00","10:20:00","it:1:2:0:1","2","0","0"
            "d1","10:55:00","10:55:00","it:1:4:0:1","3","0","0"
            """,
        ).use { tt ->
            val c = tt.connections("it:1:1", "it:1:4", at, 5).map(::hm)
            assertTrue("10:00-10:50/100+200" in c, c.toString())
            assertTrue("10:00-10:55/100" in c, c.toString())
        }
    }

    @Test fun noBoardingWhereNotAllowed() {
        load(
            listOf("b1" to "bus", "f1" to "fast", "f2" to "fast"),
            """
            "b1","10:00:00","10:00:00","it:1:1:0:1","1","0","0"
            "b1","10:20:00","10:20:00","it:1:2:0:1","2","0","0"
            "f1","10:25:00","10:25:00","it:1:2:0:1","1","1","0"
            "f1","10:50:00","10:50:00","it:1:4:0:1","2","0","0"
            "f2","11:25:00","11:25:00","it:1:2:0:1","1","0","0"
            "f2","11:50:00","11:50:00","it:1:4:0:1","2","0","0"
            """,
        ).use { tt ->
            assertEquals(listOf("10:00-11:50/100+200"), tt.connections("it:1:1", "it:1:4", at, 5).map(::hm))
        }
    }

    @Test fun acrossMidnight() {
        load(
            listOf("b1" to "bus", "f1" to "fast"),
            """
            "b1","23:40:00","23:40:00","it:1:1:0:1","1","0","0"
            "b1","23:55:00","23:55:00","it:1:2:0:1","2","0","0"
            "f1","24:10:00","24:10:00","it:1:2:0:1","1","0","0"
            "f1","24:40:00","24:40:00","it:1:4:0:1","2","0","0"
            """,
        ).use { tt ->
            val c = tt.connections("it:1:1", "it:1:4", LocalDateTime(2026, 12, 1, 23, 0), 5)
            assertEquals(listOf("23:40-00:40/100+200"), c.map(::hm))
            assertEquals(LocalDateTime(2026, 12, 2, 0, 40), c[0].arrival.planned)
        }
    }

    @Test fun arriveByLatestInTime() {
        // Buses every hour 06:00 … 13:00, 50 minutes A → B.
        val runs = (6..13).map { h -> "b$h" to "bus" }
        val times = (6..13).joinToString("\n") { h ->
            val hh = h.toString().padStart(2, '0')
            "\"b$h\",\"$hh:00:00\",\"$hh:00:00\",\"it:1:1:0:1\",\"1\",\"0\",\"0\"\n" +
                "\"b$h\",\"$hh:50:00\",\"$hh:50:00\",\"it:1:2:0:1\",\"2\",\"0\",\"0\""
        }
        load(runs, times).use { tt ->
            // Arrive at B by 11:00: the 10:00 bus (10:50) is the last in time, 11:00 (11:50) is too late.
            val c = tt.connectionsArrivingBy("it:1:1", "it:1:2", LocalDateTime(2026, 12, 1, 11, 0), limit = 2)
            assertEquals(listOf("09:00-09:50/100", "10:00-10:50/100"), c.map(::hm))
            // At the target counts.
            assertEquals("10:00-10:50/100", tt.connectionsArrivingBy("it:1:1", "it:1:2", LocalDateTime(2026, 12, 1, 10, 50), 1).single().let(::hm))
            // Nothing leaves in the 3 h before 17:00: the window is widened to 12 h, back to the 06:00 bus.
            val late = tt.connectionsArrivingBy("it:1:1", "it:1:2", LocalDateTime(2026, 12, 1, 17, 0), 12)
            assertEquals((6..13).map { h -> "${h.toString().padStart(2, '0')}:00-${h.toString().padStart(2, '0')}:50/100" }, late.map(::hm))
        }
    }

    @Test fun unreachable() {
        load(
            listOf("b1" to "bus"),
            """
            "b1","10:00:00","10:00:00","it:1:1:0:1","1","0","0"
            "b1","10:20:00","10:20:00","it:1:2:0:1","2","0","0"
            """,
        ).use { tt ->
            assertTrue(tt.connections("it:1:1", "it:1:5", at, 5).isEmpty())
        }
    }

    private fun full(c: Connection) = c.legs.joinToString(" | ") {
        "${it.line ?: "walk"}#${it.offlineRef} ${it.from.name}@${it.from.planned!!.toLocalTime()} -> ${it.to.name}@${it.to.planned!!.toLocalTime()}"
    }

    /** Pins the exact connection lists, including tie-breaking between hops with equal times. */
    @Test fun sameConnectionsAfterSortRewrite() {
        load(
            listOf("b1" to "bus", "b2" to "bus", "b3" to "bus", "f1" to "fast", "f2" to "fast", "r1" to "rail", "n1" to "bus", "n2" to "fast"),
            """
            "b1","10:00:00","10:00:00","it:1:1:0:1","1","0","0"
            "b1","10:20:00","10:20:00","it:1:2:0:1","2","0","0"
            "b1","10:45:00","10:45:00","it:1:4:0:1","3","0","0"
            "b2","10:00:00","10:00:00","it:1:1:0:1","1","0","0"
            "b2","10:20:00","10:20:00","it:1:2:0:1","2","0","0"
            "b2","10:45:00","10:45:00","it:1:4:0:1","3","0","0"
            "b3","10:30:00","10:30:00","it:1:1:0:1","1","0","0"
            "b3","10:50:00","10:51:00","it:1:2:0:1","2","0","0"
            "b3","11:30:00","11:30:00","it:1:4:0:1","3","0","0"
            "f1","10:25:00","10:25:00","it:1:2:0:1","1","0","0"
            "f1","10:50:00","10:50:00","it:1:4:0:1","2","0","0"
            "f2","11:00:00","11:00:00","it:1:2:0:1","1","1","0"
            "f2","11:25:00","11:25:00","it:1:4:0:1","2","0","0"
            "r1","10:26:00","10:26:00","it:1:3:0:1","1","0","0"
            "r1","10:49:00","10:49:00","it:1:4:0:1","2","0","0"
            "r1","11:40:00","11:40:00","it:1:5:0:1","3","0","0"
            "n1","23:40:00","23:40:00","it:1:1:0:1","1","0","0"
            "n1","23:55:00","23:55:00","it:1:2:0:1","2","0","0"
            "n2","24:10:00","24:10:00","it:1:2:0:1","1","0","0"
            "n2","24:40:00","24:40:00","it:1:4:0:1","2","0","0"
            """,
        ).use { tt ->
            fun q(from: String, to: String, t: LocalDateTime) =
                tt.connections(from, to, t, 5).map(::full)
            val day = LocalDateTime(2026, 12, 1, 9, 0)
            val actual = listOf(
                q("it:1:1", "it:1:4", day),
                q("it:1:1", "it:1:5", day),
                q("it:1:2", "it:1:4", LocalDateTime(2026, 12, 1, 10, 30)),
                q("it:1:1", "it:1:4", LocalDateTime(2026, 12, 1, 23, 0)),
                q("it:1:4", "it:1:1", day),
            )
            assertEquals(listOf(
            listOf(
                "100#OfflineTripRef(trip=1, serviceDay=2026-12-01, fromSeq=1, toSeq=3) A@10:00 -> C@10:45",
                "100#OfflineTripRef(trip=3, serviceDay=2026-12-01, fromSeq=1, toSeq=3) A@10:30 -> C@11:30",
                "100#OfflineTripRef(trip=1, serviceDay=2026-12-02, fromSeq=1, toSeq=3) A@10:00 -> C@10:45",
            ),
            listOf(
                "100#OfflineTripRef(trip=1, serviceDay=2026-12-01, fromSeq=1, toSeq=2) A@10:00 -> B@10:20 | walk#null B@10:20 -> B2@10:23:57 | R#OfflineTripRef(trip=6, serviceDay=2026-12-01, fromSeq=1, toSeq=3) B2@10:26 -> D@11:40",
            ),
            listOf(
                "100#OfflineTripRef(trip=3, serviceDay=2026-12-01, fromSeq=2, toSeq=3) B@10:51 -> C@11:30",
                "200#OfflineTripRef(trip=8, serviceDay=2026-12-01, fromSeq=1, toSeq=2) B@00:10 -> C@00:40",
                "100#OfflineTripRef(trip=1, serviceDay=2026-12-02, fromSeq=2, toSeq=3) B@10:20 -> C@10:45",
                "200#OfflineTripRef(trip=4, serviceDay=2026-12-02, fromSeq=1, toSeq=2) B@10:25 -> C@10:50",
            ),
            listOf(
                "100#OfflineTripRef(trip=7, serviceDay=2026-12-01, fromSeq=1, toSeq=2) A@23:40 -> B@23:55 | 200#OfflineTripRef(trip=8, serviceDay=2026-12-01, fromSeq=1, toSeq=2) B@00:10 -> C@00:40",
                "100#OfflineTripRef(trip=1, serviceDay=2026-12-02, fromSeq=1, toSeq=3) A@10:00 -> C@10:45",
                "100#OfflineTripRef(trip=3, serviceDay=2026-12-02, fromSeq=1, toSeq=3) A@10:30 -> C@11:30",
            ),
            listOf(),
        ), actual)
        }
    }
}
