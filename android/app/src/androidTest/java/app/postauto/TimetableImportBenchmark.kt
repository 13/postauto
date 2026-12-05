package app.postauto

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.postauto.core.CsvReader
import app.postauto.core.GtfsImporter
import app.postauto.core.ShapeCollector
import app.postauto.core.ZipArchive
import app.postauto.core.at
import app.postauto.core.openSql
import app.postauto.core.parseGtfsTime
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import okio.blackholeSink
import okio.buffer
import okio.use
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertTrue

/**
 * The timetable import on a real phone, by phase. Opt-in: needs the real feed pushed to /data/local/tmp,
 * and a non-debuggable build (a debuggable one runs several times slower on ART):
 *
 *     adb push sta.zip /data/local/tmp/sta.zip
 *     ./gradlew :app:connectedAndroidTest -Ppostauto.bench=true \
 *         -Pandroid.testInstrumentationRunnerArguments.class=app.postauto.TimetableImportBenchmark
 *     adb logcat -s bench
 */
@RunWith(AndroidJUnit4::class)
class TimetableImportBenchmark {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    /** The feed pushed by adb, copied (with the shell's rights) to the app's cache, where the app keeps its own. */
    private fun feed(): File {
        val local = File(ctx.cacheDir, "sta.zip")
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        val size = ui.executeShellCommand("stat -c %s $PUSHED").use { fd ->
            ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().readText().trim().toLongOrNull()
        }
        assumeTrue("no feed at $PUSHED", size != null && size > 0)
        if (local.length() != size) {
            ui.executeShellCommand("cat $PUSHED").use { fd ->
                ParcelFileDescriptor.AutoCloseInputStream(fd).use { input -> local.outputStream().use { input.copyTo(it, 1 shl 16) } }
            }
        }
        assertTrue(local.length() == size, "copied ${local.length()} of $size bytes")
        return local
    }

    private companion object {
        const val PUSHED = "/data/local/tmp/sta.zip"
    }

    private fun log(msg: String) {
        Log.i("bench", msg)
        println("bench: $msg")
    }

    private inline fun <T> timed(label: String, block: () -> T): T {
        val t0 = System.nanoTime()
        return block().also { log("$label: ${(System.nanoTime() - t0) / 1_000_000} ms") }
    }

    @Test fun importPhases() {
        val zipFile = feed()
        val zipPath = zipFile.toOkioPath()
        val rounds = InstrumentationRegistry.getArguments().getString("rounds")?.toInt() ?: 2

        ZipArchive.open(FileSystem.SYSTEM, zipPath).use { z ->
            // Inflate and CRC only: the floor for reading each file.
            for (name in listOf("stop_times.txt", "shapes.txt")) {
                timed("inflate+crc $name") { z.read(name)!!.use { it.readAll(blackholeSink()) } }
            }
            // stop_times parsed as the import does, without SQLite.
            timed("parse stop_times (no sql)") {
                var sum = 0L
                z.read("stop_times.txt")!!.use { input ->
                    val r = CsvReader(input)
                    val cTrip = r.col("trip_id"); val cSeq = r.col("stop_sequence"); val cStop = r.col("stop_id")
                    val cArr = r.col("arrival_time"); val cDep = r.col("departure_time")
                    r.forEach { row ->
                        sum += row.at(cTrip).length + row.at(cStop).length + row.at(cSeq).trim().toInt() +
                            (parseGtfsTime(row.at(cArr)) ?: 0) + (parseGtfsTime(row.at(cDep)) ?: 0)
                    }
                }
                sum
            }
            // shapes alone (all ids wanted: an upper bound of what the import keeps).
            timed("shapes alone") {
                val ids = HashSet<String>()
                z.read("trips.txt")!!.use { input ->
                    val r = CsvReader(input)
                    val c = r.col("shape_id")
                    r.forEach { row -> row.at(c).takeIf { it.isNotEmpty() }?.let(ids::add) }
                }
                val s = ShapeCollector(ids)
                z.read("shapes.txt")!!.use { s.read(it) {} }
                s.geometries.size
            }
        }

        repeat(rounds) { round ->
            val db = File(ctx.cacheDir, "bench.db")
            db.delete()
            File(db.path + "-journal").delete()
            val marks = listOf(0.01f to "schema+check", 0.04f to "stops", 0.08f to "routes/cal/trips", 0.85f to "stop_times+shapes",
                0.86f to "write rest", 0.99f to "indexes", 1f to "analyze")
            val hit = LongArray(marks.size)
            val t0 = System.nanoTime()
            openSql(db.path).use { sql ->
                sql.execute("PRAGMA journal_mode=OFF")
                sql.execute("PRAGMA synchronous=OFF")
                ZipArchive.open(FileSystem.SYSTEM, zipPath).use { z ->
                    runBlocking {
                        GtfsImporter(sql) { p ->
                            val now = System.nanoTime()
                            marks.forEachIndexed { i, (at, _) -> if (p >= at - 1e-4f && hit[i] == 0L) hit[i] = now }
                        }.import(z, "bench", "0")
                    }
                }
                val total = (System.nanoTime() - t0) / 1_000_000
                var prev = t0
                val phases = marks.indices.joinToString(", ") { i ->
                    "${marks[i].second} ${(hit[i] - prev) / 1_000_000}".also { prev = hit[i] }
                }
                val rows = sql.query("SELECT value FROM meta WHERE key='st_rows'") { it.str(0) }.single()
                val shapes = sql.query("SELECT count(*), sum(length(pts)) FROM shape") { "${it.long(0)}/${it.long(1)}" }.single()
                log("import round ${round + 1}: $total ms ($phases), st_rows $rows, shapes $shapes, db ${db.length() / 1_000_000} MB")
                assertTrue(rows!!.toLong() > 1_000_000)
            }
            db.delete()
        }
    }
}
