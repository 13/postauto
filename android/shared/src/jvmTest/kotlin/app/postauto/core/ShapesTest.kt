package app.postauto.core

import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import okio.Buffer
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import kotlin.test.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ShapesTest {
    @Test fun codecRoundTrip() {
        val lat = intArrayOf(4669000, 4669012, 4668990, -100, 0)
        val lon = intArrayOf(1117000, 1116950, 1117300, 200, -1)
        val bytes = ShapeCodec.encode(lat, lon)
        val (la, lo, n) = ShapeCodec.decodeE5(bytes)
        assertEquals(5, n)
        assertTrue(lat.contentEquals(la.copyOf(n)))
        assertTrue(lon.contentEquals(lo.copyOf(n)))
        assertEquals(46.69 to 11.17, ShapeCodec.decode(bytes).first())
        // Small steps take a byte or two each.
        assertTrue(ShapeCodec.encode(intArrayOf(4669000, 4669010), intArrayOf(1117000, 1117010)).size <= 10)
    }

    @Test fun parseDecimalToE5() {
        assertEquals(4649747, parseE5("46.49747354".encodeToByteArray(), 0, 11))
        assertEquals(4649748, parseE5("46.497475".encodeToByteArray(), 0, 9))
        assertEquals(-1135958, parseE5("-11.35957903".encodeToByteArray(), 0, 12))
        assertEquals(1100000, parseE5(" 11 ".encodeToByteArray(), 0, 4))
        assertEquals(1234, parseE5("1.234e-2".encodeToByteArray(), 0, 8))
        assertNull(parseE5("".encodeToByteArray(), 0, 0))
        assertNull(parseE5("x".encodeToByteArray(), 0, 1))
    }

    @Test fun simplifyDropsPointsOnAStraightLine() {
        // 100 points along a straight street, one corner 50 m off it.
        val lat = IntArray(101) { 4669000 + it * 10 }
        val lon = IntArray(101) { if (it == 50) 1117000 + 65 else 1117000 }
        val keep = simplifyE5(lat, lon, 101, 4.0)
        assertEquals(listOf(0, 49, 50, 51, 100), keep.toList())
        assertEquals(listOf(0, 1), simplifyE5(lat, lon, 2).toList())
    }

    private fun collect(csv: String, wanted: Set<String>): ShapeCollector =
        ShapeCollector(wanted).apply { read(Buffer().writeUtf8(csv.trimIndent() + "\n")) }

    @Test fun collectorDedupesAndSkipsUnwanted() {
        val c = collect(
            """
            shape_id,shape_pt_lat,shape_pt_lon,shape_pt_sequence,shape_dist_traveled
            "a","46.69000","11.17000","1","0"
            "a","46.69100","11.17000","2","111"
            "a","46.69100","11.17000","3","111"
            "a","46.69200","11.17000","4","222"
            "b","46.69000","11.17000","1","0"
            "b","46.69200","11.17000","2","222"
            "c","46.60000","11.10000","1","0"
            "c","46.61000","11.10000","2","0"
            "unused","1","1","1","0"
            "unused","2","2","2","0"
            """,
            setOf("a", "b", "c"),
        )
        // a (straight, its middle point dropped) and b are the same way.
        assertEquals(c.shapeIndex["a"], c.shapeIndex["b"])
        assertEquals(2, c.shapeIndex.values.toSet().size)
        assertNull(c.shapeIndex["unused"])
        assertEquals(listOf(46.69 to 11.17, 46.692 to 11.17), ShapeCodec.decode(c.geometries[c.shapeIndex["a"]!!]))
    }

    @Test fun collectorSortsAndJoinsSplitShapes() {
        val c = collect(
            """
            shape_id,shape_pt_sequence,shape_pt_lat,shape_pt_lon
            a,3,46.70,11.20
            a,1,46.69,11.17
            b,1,46.60,11.10
            b,2,46.61,11.10
            a,5,46.72,11.30
            a,4,46.71,11.22
            """,
            setOf("a", "b"),
        )
        val a = ShapeCodec.decode(c.geometries[c.shapeIndex["a"]!!]).map { it.first }
        assertEquals(listOf(46.69, 46.70, 46.71, 46.72), a)
    }

    private fun badPointIsSkipped(badLat: String) {
        val c = collect(
            """
            shape_id,shape_pt_lat,shape_pt_lon,shape_pt_sequence
            s,$badLat,11.1,1
            s,46.0,11.0,2
            s,46.1,11.1,3
            """,
            setOf("s"),
        )
        val pts = ShapeCodec.decode(c.geometries[c.shapeIndex["s"]!!])
        assertEquals(2, pts.size)
        assertTrue(pts.all { it.first in -90.0..90.0 })
    }

    @Test fun nanPointIsSkipped() = badPointIsSkipped("NaN")

    @Test fun infiniteAndOverflowingPointsAreSkipped() {
        badPointIsSkipped("Infinity")
        badPointIsSkipped("-Infinity")
        badPointIsSkipped("123456789")
        badPointIsSkipped("1e300")
    }

    @Test fun interleavedShapesAreKept() {
        val c = collect(
            """
            shape_id,shape_pt_lat,shape_pt_lon,shape_pt_sequence
            s1,46.0,11.0,1
            s2,46.2,11.2,1
            s1,46.01,11.0,2
            s2,46.21,11.2,2
            """,
            setOf("s1", "s2"),
        )
        assertEquals(setOf("s1", "s2"), c.shapeIndex.keys)
        for (id in listOf("s1", "s2")) assertEquals(2, ShapeCodec.decode(c.geometries[c.shapeIndex[id]!!]).size)
    }

    private val zipFile = File.createTempFile("gtfs", ".zip")

    @AfterEach fun cleanup() {
        zipFile.delete()
    }

    @Test fun importKeepsTheTripsShape() {
        val files = mapOf(
            "stops.txt" to "stop_id,stop_name,stop_lat,stop_lon\nit:1:10:0:1,A,46.69,11.17\nit:1:20:0:1,B,46.70,11.17",
            "routes.txt" to "route_id,route_short_name,route_type\nr1,1,3",
            "calendar.txt" to "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\nWK,1,1,1,1,1,1,1,20261201,20271211",
            "trips.txt" to "route_id,service_id,trip_id,shape_id\nr1,WK,t1,s1\nr1,WK,t2,\nr1,WK,t3,s2",
            "stop_times.txt" to "trip_id,arrival_time,departure_time,stop_id,stop_sequence\n" +
                "t1,10:00:00,10:00:00,it:1:10:0:1,1\nt1,10:05:00,10:05:00,it:1:20:0:1,2\n" +
                "t2,11:00:00,11:00:00,it:1:10:0:1,1\nt2,11:05:00,11:05:00,it:1:20:0:1,2\n" +
                "t3,12:00:00,12:00:00,it:1:10:0:1,1\nt3,12:05:00,12:05:00,it:1:20:0:1,2",
            "shapes.txt" to "shape_id,shape_pt_lat,shape_pt_lon,shape_pt_sequence\n" +
                "s1,46.69,11.17,1\ns1,46.695,11.175,2\ns1,46.70,11.17,3\n" +
                "s2,46.69,11.17,1\ns2,46.695,11.175,2\ns2,46.70,11.17,3",
        )
        ZipOutputStream(zipFile.outputStream()).use { z ->
            files.forEach { (name, body) ->
                z.putNextEntry(ZipEntry(name))
                z.write((body + "\n").toByteArray())
                z.closeEntry()
            }
        }
        val sql = openSql(":memory:")
        runBlocking { GtfsImporter(sql).import(ZipArchive.open(FileSystem.SYSTEM, zipFile.path.toPath()), "test", "now") }
        OfflineTimetable(sql).use { tt ->
            assertTrue(tt.hasShapes)
            val day = LocalDate(2026, 12, 7)
            val t1 = assertNotNull(tt.tripByGid("t1", day))
            assertEquals(listOf(46.69 to 11.17, 46.695 to 11.175, 46.70 to 11.17), tt.tripShape(t1))
            assertNull(tt.tripShape(assertNotNull(tt.tripByGid("t2", day))), "a trip without shape")
            assertNull(tt.tripByGid("nope", day))
            // s1 and s2 are the same way: stored once.
            assertEquals(1L, sql.query("SELECT count(*) FROM shape") { it.long(0) }.single())
            assertFalse(sql.query("SELECT shape FROM trip WHERE gid = 't3'") { it.isNull(0) }.single())
        }
    }
}
