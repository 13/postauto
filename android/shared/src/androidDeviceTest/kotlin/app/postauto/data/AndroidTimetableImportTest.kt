package app.postauto.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.postauto.core.nowLocal
import com.russhwolf.settings.MapSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import okio.Path.Companion.toPath
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Download → import → swap → query through the real Android SQLite driver. The JVM tests use the bundled driver,
 * which missed that androidx.sqlite's Android driver crashes on `PRAGMA journal_mode` stepped past its row.
 */
@RunWith(AndroidJUnit4::class)
class AndroidTimetableImportTest {
    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "import-test").apply { deleteRecursively() }

    @AfterTest fun cleanUp() {
        dir.deleteRecursively()
    }

    private val feed: ByteArray = run {
        val from = nowLocal().date
        val ymd = { d: LocalDate -> "%04d%02d%02d".format(d.year, d.month.ordinal + 1, d.day) }
        val files = mapOf(
            "stops.txt" to "stop_id,stop_name,stop_lat,stop_lon\nit:1:10:0:1,\"Tirolo, Autostazione\",46.69,11.17\nit:1:20:0:1,\"Merano, Stazione\",46.67,11.15",
            "routes.txt" to "route_id,route_short_name,route_type\nr,221,3",
            "calendar.txt" to "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n" +
                "D,1,1,1,1,1,1,1,${ymd(from)},${ymd(LocalDate(from.year + 1, from.month, 1))}",
            "trips.txt" to "route_id,service_id,trip_id,trip_headsign\nr,D,t1,Merano",
            "stop_times.txt" to "trip_id,arrival_time,departure_time,stop_id,stop_sequence\nt1,23:50:00,23:50:00,it:1:10:0:1,1\nt1,24:10:00,24:10:00,it:1:20:0:1,2",
        )
        ByteArrayOutputStream().also { bo ->
            ZipOutputStream(bo).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write((b + "\n").toByteArray()); z.closeEntry() } }
        }.toByteArray()
    }

    private val http = HttpClient(MockEngine {
        respond(feed, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, feed.size.toString()))
    })

    @Test fun downloadImportAndQueryOnAndroidDriver() = runBlocking {
        val store = TimetableStore(dir.path.toPath() / "data", dir.path.toPath() / "cache", MapSettings(), http = http)
        store.update(force = true)
        assertTrue(store.status.value is TimetableStore.Status.Ready)
        val midnight = LocalDateTime(nowLocal().date, LocalTime(0, 0))
        assertEquals(listOf("221"), store.read { tt -> tt.departures("it:1:10", midnight, 1).map { it.line } })
        // A second import replaces the open database under the same store.
        store.update(force = true)
        assertEquals(listOf("221"), store.read { tt -> tt.departures("it:1:10", midnight, 1).map { it.line } })
    }
}
