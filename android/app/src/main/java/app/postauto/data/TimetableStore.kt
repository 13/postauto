package app.postauto.data

import app.postauto.core.*
import android.content.Context
import app.postauto.core.GtfsImporter
import app.postauto.core.OfflineTimetable
import androidx.core.content.edit
import app.postauto.core.nowLocal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import okio.FileSystem
import okio.Path.Companion.toPath
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/** Owns the on-device offline timetable: download, import, atomic swap, and open handle. */
class TimetableStore(private val context: Context) {

    sealed interface Status {
        data object Missing : Status
        data class Ready(val validFrom: LocalDate?, val validTo: LocalDate?, val importedAt: LocalDateTime?, val sizeBytes: Long) : Status
    }

    data class Progress(val phase: Phase, val fraction: Float?)

    enum class Phase { DOWNLOADING, IMPORTING }

    private val dbFile get() = context.getDatabasePath("timetable.db")
    private val mutex = Mutex()

    /** Guards [timetable]: queries hold the read lock, so an update can never close the database under them. */
    private val lock = ReentrantReadWriteLock()

    @Volatile
    private var timetable: OfflineTimetable? = null

    val hasTimetable: Boolean get() = timetable != null

    /** Runs [block] on the open timetable (null if there is none). Blocking: call from an IO thread. */
    fun <T> read(block: (OfflineTimetable) -> T): T? = lock.read { timetable?.let(block) }

    private fun swap(new: OfflineTimetable?) = lock.write {
        timetable?.close()
        timetable = new
    }

    private val _status = MutableStateFlow<Status>(Status.Missing)
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    /** Called whenever a new timetable was opened (to rebuild search index etc.). */
    var onOpened: (OfflineTimetable) -> Unit = {}

    suspend fun open() = withContext(Dispatchers.IO) {
        mutex.withLock { openLocked() }
    }

    private fun openLocked() {
        swap(null)
        val f = dbFile
        if (!f.exists()) {
            _status.value = Status.Missing
            return
        }
        try {
            val tt = OfflineTimetable(openSql(f.path))
            if (tt.meta["schema"] != GtfsImporter.SCHEMA_VERSION) {
                tt.close()
                f.delete()
                _status.value = Status.Missing
                return
            }
            swap(tt)
            _status.value = Status.Ready(
                tt.validFrom,
                tt.validTo,
                tt.meta["imported_at"]?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() },
                f.length(),
            )
            onOpened(tt)
        } catch (e: Exception) {
            f.delete()
            _status.value = Status.Missing
            _lastError.value = e.message
        }
    }

    /** Remembers the size of the last downloaded feed and when an unchanged feed was last confirmed. */
    private val sp = context.getSharedPreferences("timetable_store", Context.MODE_PRIVATE)

    private val checkedAt: LocalDateTime?
        get() = sp.getString(KEY_CHECKED_AT, null)?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }

    fun isStale(maxAge: Duration = 6.days): Boolean {
        val s = status.value as? Status.Ready ?: return true
        val last = listOfNotNull(s.importedAt, checkedAt).maxOrNull() ?: return true
        return between(last, nowLocal()) > maxAge
    }

    /**
     * The server sends neither ETag nor Last-Modified, but it does send the size. A feed of exactly the same size
     * as the last one is (practically) the same feed, so the scheduled update can skip the 70 MB download.
     */
    private fun unchangedOnServer(url: String): Boolean {
        if (timetable == null) return false
        val known = sp.getLong(KEY_FEED_SIZE, -1L).takeIf { it > 0 } ?: return false
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "HEAD"
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.responseCode == 200 && conn.contentLengthLong == known
        } catch (_: IOException) {
            false
        } finally {
            conn.disconnect()
        }
    }

    /** Downloads the GTFS feed and rebuilds the database. Safe to call concurrently (second caller waits). */
    suspend fun update(force: Boolean = true, url: String = GTFS_URL) = withContext(Dispatchers.IO) {
        mutex.withLock {
            // Checked under the lock: a job that waited for a concurrent update must not download again.
            if (!force && !isStale()) return@withLock
            if (!force && unchangedOnServer(url)) {
                sp.edit { putString(KEY_CHECKED_AT, nowLocal().let { LocalDateTime(it.date, kotlinx.datetime.LocalTime(it.hour, it.minute, it.second)) }.toString()) }
                return@withLock
            }
            val zip = File(context.cacheDir, "gtfs.zip")
            val tmp = File(dbFile.parentFile, "timetable.tmp.db")
            try {
                _lastError.value = null
                _progress.value = Progress(Phase.DOWNLOADING, null)
                val size = download(url, zip) { _progress.value = Progress(Phase.DOWNLOADING, it) }
                _progress.value = Progress(Phase.IMPORTING, 0f)
                tmp.parentFile?.mkdirs()
                tmp.delete()
                File(tmp.path + "-journal").delete()
                openSql(tmp.path).use { sql ->
                    // journal_mode returns a row, so run it as a query.
                    sql.query("PRAGMA journal_mode=OFF") { }
                    sql.execute("PRAGMA synchronous=OFF")
                    ZipArchive.open(FileSystem.SYSTEM, zip.path.toPath()).use { z ->
                        GtfsImporter(sql) { _progress.value = Progress(Phase.IMPORTING, it) }
                            .import(z, url, nowLocal().let { LocalDateTime(it.date, kotlinx.datetime.LocalTime(it.hour, it.minute, it.second)) }.toString())
                    }
                }
                swap(null)
                if (!tmp.renameTo(dbFile)) {
                    dbFile.delete()
                    if (!tmp.renameTo(dbFile)) throw IOException("could not replace timetable")
                }
                openLocked()
                sp.edit {
                    putLong(KEY_FEED_SIZE, size)
                    remove(KEY_CHECKED_AT)
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) _lastError.value = e.message ?: e.javaClass.simpleName
                tmp.delete()
                if (timetable == null) openLocked()
                throw e
            } finally {
                zip.delete()
                _progress.value = null
            }
        }
    }

    /** Returns the number of bytes downloaded. */
    private fun download(url: String, target: File, onProgress: (Float?) -> Unit): Long {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong
            return conn.inputStream.use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (done - lastReport > 512 * 1024) {
                            lastReport = done
                            onProgress(if (total > 0) done.toFloat() / total else null)
                        }
                    }
                    done
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val USER_AGENT = "postauto-android"
        private const val KEY_FEED_SIZE = "feed_size"
        private const val KEY_CHECKED_AT = "checked_at"
        const val GTFS_URL = "https://gtfs.api.opendatahub.com/v1/dataset/sta-time-tables/raw"
    }
}
