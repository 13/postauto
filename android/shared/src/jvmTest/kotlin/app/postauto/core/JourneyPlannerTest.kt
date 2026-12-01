package app.postauto.core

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

    // A — B — C on one line, B' is 150 m from B, D is far away. Trains run B' → C.
    private val stops = """
        stop_id,stop_name,stop_lat,stop_lon
        "it:1:1:0:1","A","46.000","11.000"
        "it:1:2:0:1","B","46.100","11.000"
        "it:1:3:0:1","B2","46.10135","11.000"
        "it:1:4:0:1","C","46.300","11.000"
        "it:1:5:0:1","D","46.900","11.900"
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
        GtfsImporter(sql).import(ZipArchive.open(FileSystem.SYSTEM, zipFile.path.toPath()), "test", "now")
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
}
