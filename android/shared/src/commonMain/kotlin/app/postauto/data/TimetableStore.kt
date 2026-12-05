package app.postauto.data

import app.postauto.core.GtfsImporter
import app.postauto.core.FeedRejected
import app.postauto.core.OfflineTimetable
import app.postauto.core.Sql
import app.postauto.core.ZipArchive
import app.postauto.core.between
import app.postauto.core.nowLocal
import app.postauto.core.Log
import app.postauto.core.log
import app.postauto.core.openSql
import app.postauto.core.sharedHttpClient
import app.postauto.core.IO
import com.russhwolf.settings.Settings
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.daysUntil
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.buffer
import okio.use
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/** Owns the on-device offline timetable: download, import, atomic swap, and open handle. */
class TimetableStore(
    private val dataDir: Path,
    private val cacheDir: Path,
    /** Remembers the size of the last downloaded feed and when an unchanged feed was last confirmed. */
    private val sp: Settings,
    private val fs: FileSystem = FileSystem.SYSTEM,
    private val http: HttpClient = sharedHttpClient,
    /** Longest silence tolerated mid-download (the JVM engine ignores socket timeouts). */
    private val stallTimeout: Duration = 60.seconds,
) {

    sealed interface Status {
        data object Missing : Status
        data class Ready(val validFrom: LocalDate?, val validTo: LocalDate?, val importedAt: LocalDateTime?, val sizeBytes: Long) : Status
    }

    data class Progress(val phase: Phase, val fraction: Float?)

    enum class Phase { DOWNLOADING, IMPORTING }

    private val dbFile get() = dataDir / DB_NAME
    private val mutex = Mutex()

    /** Guards [timetable]: queries hold the lock, so an update can never close the database under them. */
    private val lock = reentrantLock()

    @Volatile
    private var timetable: OfflineTimetable? = null

    val hasTimetable: Boolean get() = timetable != null

    /** Runs [block] on the open timetable (null if there is none). Blocking: call from an IO thread. */
    fun <T> read(block: (OfflineTimetable) -> T): T? = lock.withLock { timetable?.let(block) }

    private fun swap(new: OfflineTimetable?) = lock.withLock {
        timetable?.close()
        timetable = new
    }

    private val _status = MutableStateFlow<Status>(Status.Missing)
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _interrupted = MutableStateFlow(false)

    /** The last download was stopped from outside (e.g. by the system) and will be retried. The UI supplies the text. */
    val interrupted: StateFlow<Boolean> = _interrupted.asStateFlow()

    /** Called whenever a new timetable was opened (to rebuild search index etc.). */
    var onOpened: (OfflineTimetable) -> Unit = {}

    suspend fun open() = withContext(IO) {
        mutex.withLock {
            // Holding the mutex means no update() is running (it holds the mutex while it writes timetable.tmp.db),
            // so any tmp file left here is an orphan of a killed process. A `!mutex.isLocked` guard would be wrong:
            // open() itself holds the mutex, so it would never be true here. openLocked() is not used for this
            // because update() calls it with its own tmp file already moved or deleted.
            fs.delete(dataDir / "timetable.tmp.db")
            fs.delete(dataDir / "timetable.tmp.db-journal")
            openLocked()
        }
    }

    private fun openLocked() {
        swap(null)
        val f = dbFile
        if (!fs.exists(f)) {
            _status.value = Status.Missing
            return
        }
        val tt = try {
            val sql = openSql(f.toString())
            val opened = try {
                OfflineTimetable(sql)
            } catch (e: Throwable) {
                sql.close()
                throw e
            }
            opened.also { tt ->
                if (tt.meta["schema"] != GtfsImporter.SCHEMA_VERSION) {
                    tt.close()
                    fs.delete(f)
                    _status.value = Status.Missing
                    return
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            swap(null)
            // Only a file SQLite itself calls corrupt is deleted; a transient failure (I/O, locked, out of memory)
            // must not destroy a good 70 MB timetable.
            if (CORRUPT_MARKERS.any { e.message?.contains(it, ignoreCase = true) == true }) fs.delete(f)
            _status.value = Status.Missing
            _lastError.value = e.message
            return
        }
        swap(tt)
        _status.value = Status.Ready(
            tt.validFrom,
            tt.validTo,
            tt.meta["imported_at"]?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() },
            fs.metadataOrNull(f)?.size ?: 0L,
        )
        try {
            onOpened(tt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("onOpened failed: ${e.message}")
        }
    }

    private val checkedAt: LocalDateTime?
        get() = sp.getStringOrNull(KEY_CHECKED_AT)?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }

    /** A timetable imported before GTFS ids were kept cannot be matched to realtime data: re-import it. */
    val needsRealtimeIds: Boolean
        get() = status.value is Status.Ready && timetable?.hasRealtimeIds == false

    /**
     * A timetable imported before wheelchair and bike info was kept. It stays in use (that info shows as unknown); the
     * next scheduled update re-imports even if the feed is unchanged on the server (but not a feed it rejected), so
     * no extra download is forced.
     */
    val needsTripAccess: Boolean
        get() = status.value is Status.Ready && timetable?.hasTripAccess == false

    /**
     * A timetable imported before the trips' street geometry was kept (format [GtfsImporter.SHAPES_VERSION]). It stays
     * in use (the ride map draws straight lines offline), but counts as stale, so the next update (on Wi-Fi unless
     * asked otherwise) downloads and re-imports it even if the feed is unchanged on the server (but never a feed it
     * rejected: see [unchangedOnServer]).
     */
    val needsShapes: Boolean
        get() = status.value is Status.Ready && timetable?.hasShapes == false

    /**
     * Due for a check with the server: no timetable, an old format, expired, or last imported or checked more than
     * [maxAge] ago. While the timetable ends within [ENDING_SOON_DAYS] days the provider may publish the next one
     * any day (STA dropped the next timetable year from the feed a week before the December change, 2026), so then
     * a day is enough: the check is a size request, the 155 MB download only happens once the feed changed.
     * An import or check time in the future (the clock was wrong then, or is now) proves nothing: stale.
     */
    fun isStale(maxAge: Duration = 6.days): Boolean {
        if (needsRealtimeIds || needsShapes) return true
        val s = status.value as? Status.Ready ?: return true
        val now = nowLocal()
        if (s.validTo.let { it != null && it < now.date }) return true
        val last = listOfNotNull(s.importedAt, checkedAt).maxOrNull() ?: return true
        if (last > now) return true
        val age = if (endsSoon(s.validTo, now.date)) minOf(maxAge, DAILY_CHECK) else maxAge
        return between(last, now) > age
    }

    /**
     * The server sends neither ETag nor Last-Modified, but it does send the size. A feed of exactly the same size
     * as the last one is (practically) the same feed, so the scheduled update can skip the 155 MB download.
     * (Resuming an interrupted download only activates if the server ever sends a validator; today it does not.)
     *
     * With [formatUpgrade] the current timetable lacks something a re-import adds ([needsShapes] etc.), so a feed of
     * the current size is worth downloading once; a feed of the remembered rejected size still is not, or every
     * scheduled run would download it again just to reject it again.
     */
    private suspend fun unchangedOnServer(url: String, formatUpgrade: Boolean): Boolean {
        val current = timetable ?: return false
        val known = sp.getLongOrNull(KEY_FEED_SIZE)?.takeIf { it > 0 && !formatUpgrade }
        // A feed that was rejected is not downloaded again automatically; only a forced (user) update retries it,
        // which is also how the shrink rule's third attempt (KEY_SHRINK_REJECTS) is ever reached. Once the current
        // timetable has expired a feed rejected for shrinking may well pass (the shrink check is skipped then), so it
        // is downloaded again. Any other rejection (expired, structural) would fail the same way: still skipped.
        val expired = current.validTo.let { it != null && it < nowLocal().date }
        val rejected = sp.getLongOrNull(KEY_REJECTED_SIZE)
            ?.takeIf { it > 0 && !(expired && sp.getLongOrNull(KEY_SHRINK_SIZE) == it) }
        if (known == null && rejected == null) return false
        return try {
            val res = withTimeoutOrNull(stallTimeout) {
                http.head(url) { timeout { connectTimeoutMillis = 15_000; socketTimeoutMillis = 15_000 } }
            } ?: return false
            res.status == HttpStatusCode.OK && res.contentLength().let { it != null && (it == known || it == rejected) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /** The download was stopped from outside (e.g. WorkManager); it will be retried. Cleared by the next update. */
    fun markInterrupted() {
        _interrupted.value = true
    }

    /** Downloads the GTFS feed and rebuilds the database. Safe to call concurrently (second caller waits). */
    suspend fun update(force: Boolean = true, url: String = GTFS_URL) = withContext(IO) {
        mutex.withLock {
            // Checked under the lock: a job that waited for a concurrent update must not download again.
            if (!force && !isStale()) return@withLock
            if (!force && unchangedOnServer(url, formatUpgrade = needsRealtimeIds || needsTripAccess || needsShapes)) {
                Log.i("timetable", "unchanged on server")
                sp.putString(KEY_CHECKED_AT, nowSeconds().toString())
                // Nothing new to fetch, so a partial left by a stopped download is of a feed we have or rejected.
                discardPart(cacheDir / "gtfs.zip.part")
                return@withLock
            }
            val zip = cacheDir / "gtfs.zip"
            val tmp = dataDir / "timetable.tmp.db"
            var size = 0L
            try {
                _lastError.value = null
                _interrupted.value = false
                _progress.value = Progress(Phase.DOWNLOADING, null)
                Log.i("timetable", "update started (force=$force)")
                fs.createDirectories(cacheDir)
                size = download(url, zip) { _progress.value = Progress(Phase.DOWNLOADING, it) }
                _progress.value = Progress(Phase.IMPORTING, 0f)
                fs.createDirectories(dataDir)
                fs.delete(tmp)
                fs.delete(dataDir / "timetable.tmp.db-journal")
                // No shrink check against a database that is expired (or absent): a smaller feed beats no data. A feed
                // of the same size already rejected twice for shrinking by the user's own updates is accepted on the
                // third, so a permanent cut by the provider cannot lock updates out forever. Only a forced update may
                // replace the timetable with a much smaller one: a scheduled update (which still downloads when the
                // size check fails) never accepts it, even with a count left over from older versions.
                val today = nowLocal().date
                var previousStRows = read { tt -> tt.meta["st_rows"]?.toLongOrNull()?.takeUnless { tt.validTo.let { it != null && it < today } } }
                if (force && sp.getLongOrNull(KEY_SHRINK_SIZE) == size && (sp.getIntOrNull(KEY_SHRINK_REJECTS) ?: 0) >= 2) previousStRows = null
                openSql(tmp.toString()).use { sql ->
                    // Through execute (one step), not query: androidx.sqlite's Android driver (2.7.1) wraps journal_mode
                    // statements and crashes when stepped past their single row.
                    sql.execute("PRAGMA journal_mode=OFF")
                    sql.execute("PRAGMA synchronous=OFF")
                    ZipArchive.open(fs, zip).use { z ->
                        GtfsImporter(sql) { _progress.value = Progress(Phase.IMPORTING, it) }
                            .import(z, url, nowSeconds().toString())
                    }
                    verifyImported(sql, previousStRows)
                }
                // One locked step: a reader never sees "no timetable" between closing the old database and opening
                // the new one. The old connection is closed before the move (Android keeps its -shm file open).
                lock.withLock {
                    swap(null)
                    fs.atomicMove(tmp, dbFile)
                    openLocked()
                }
                _interrupted.value = false
                Log.i("timetable", "updated (${size / 1_000_000} MB feed)")
                sp.putLong(KEY_FEED_SIZE, size)
                sp.remove(KEY_CHECKED_AT)
                sp.remove(KEY_REJECTED_SIZE)
                sp.remove(KEY_SHRINK_SIZE)
                sp.remove(KEY_SHRINK_REJECTS)
            } catch (e: Exception) {
                if (e is FeedRejected && size > 0) {
                    sp.putLong(KEY_REJECTED_SIZE, size)
                    if (e is ShrinkRejected) {
                        val same = sp.getLongOrNull(KEY_SHRINK_SIZE) == size
                        sp.putLong(KEY_SHRINK_SIZE, size)
                        // Only the user's own (forced) attempts count toward accepting the shrink; a scheduled one
                        // records the size (so it is not fetched again) but never brings acceptance closer.
                        if (force) {
                            sp.putInt(KEY_SHRINK_REJECTS, if (same) (sp.getIntOrNull(KEY_SHRINK_REJECTS) ?: 0) + 1 else 1)
                        } else if (!same) {
                            sp.remove(KEY_SHRINK_REJECTS) // counted for another size
                        }
                    } else {
                        // Failed for another reason: no longer a shrink case, so the expiry bypass must not fetch it.
                        sp.remove(KEY_SHRINK_SIZE)
                        sp.remove(KEY_SHRINK_REJECTS)
                    }
                }
                if (e !is CancellationException) {
                    _lastError.value = e.message ?: e::class.simpleName
                    Log.w("timetable", "update failed: ${e::class.simpleName}: ${e.message}")
                }
                fs.delete(tmp)
                if (timetable == null) openLocked()
                throw e
            } finally {
                fs.delete(zip)
                _progress.value = null
            }
        }
    }

    /**
     * Throws [FeedRejected] unless the freshly imported database is fit to replace the current one, or [IOException]
     * if its integrity check fails.
     */
    internal fun verifyImported(sql: Sql, previousStRows: Long?) {
        fun count(table: String) = sql.query("SELECT count(*) FROM $table") { it.long(0) }.single()
        if (count("station") == 0L) throw FeedRejected("Imported timetable has no stations")
        if (count("trip") == 0L) throw FeedRejected("Imported timetable has no trips")
        val stRows = sql.query("SELECT value FROM meta WHERE key=?", listOf("st_rows")) { it.str(0) }.singleOrNull()?.toLongOrNull() ?: 0L
        if (stRows == 0L) throw FeedRejected("Imported timetable has no stop times")
        if (previousStRows != null && stRows < previousStRows / 2.0) {
            throw ShrinkRejected("Imported timetable shrank to $stRows stop times (was $previousStRows)")
        }
        val validTo = sql.query("SELECT value FROM meta WHERE key=?", listOf("valid_to")) { it.str(0) }.singleOrNull()?.toIntOrNull() ?: 0
        val today = nowLocal().date.let { it.year * 10000 + (it.month.ordinal + 1) * 100 + it.day }
        if (validTo < today) throw FeedRejected("Imported timetable expired on $validTo")
        val check = sql.query("PRAGMA quick_check") { it.str(0) }.firstOrNull()
        // Almost always local (a torn tmp file), not the feed's fault: retried like any I/O error, never remembered.
        if (check != "ok") throw IOException("Imported timetable is corrupt: $check")
    }

    private fun nowSeconds() = nowLocal().let { LocalDateTime(it.date, LocalTime(it.hour, it.minute, it.second)) }

    /**
     * Downloads [url] to [target] via `<target>.part` and returns the file's size. A download that stops before the end
     * (cancelled by the system, stalled, connection lost) keeps its partial file and resumes from it next time with
     * `Range` + `If-Range` (only if the server sent a validator), so a slow connection still finishes the 155 MB feed across several attempts.
     */
    private suspend fun download(url: String, target: Path, onProgress: (Float?) -> Unit): Long {
        val part = target.parent!! / "${target.name}.part"
        val validator = sp.getStringOrNull(KEY_PART_VALIDATOR)
        val offset = if (validator != null) fs.metadataOrNull(part)?.size ?: 0L else 0L
        if (offset == 0L) discardPart(part)
        var complete = false
        try {
            // A range the server did not honour as asked: restart from 0, once (a fresh request cannot mismatch).
            val size = fetch(url, part, offset, validator, onProgress)
                ?: run { discardPart(part); fetch(url, part, 0L, null, onProgress) }
                ?: error("unreachable: a request from 0 never mismatches")
            fs.atomicMove(part, target)
            sp.remove(KEY_PART_VALIDATOR)
            complete = true
            return size
        } finally {
            // Whatever stopped the transfer, its bytes are kept for If-Range to vouch for; without a validator they
            // could never be resumed safely, so they go.
            if (!complete && sp.getStringOrNull(KEY_PART_VALIDATOR) == null) fs.delete(part)
        }
    }

    private fun discardPart(part: Path) {
        sp.remove(KEY_PART_VALIDATOR)
        fs.delete(part)
    }

    /**
     * One GET into [part], resuming at [offset] when it is > 0. Returns the complete file's size, or null if the server
     * answered the range with something other than the bytes from [offset] of the same file.
     */
    private suspend fun fetch(url: String, part: Path, offset: Long, validator: String?, onProgress: (Float?) -> Unit): Long? =
        http.prepareGet(url) {
            timeout {
                // The 70 MB feed outlasts the shared client's 20 s deadline; the stall guard below bounds a hung one.
                requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                connectTimeoutMillis = 15_000
                socketTimeoutMillis = 60_000
            }
            if (offset > 0 && validator != null) {
                header(HttpHeaders.Range, "bytes=$offset-")
                // The server sends the range only if the file is unchanged, the whole new file otherwise.
                header(HttpHeaders.IfRange, validator)
            }
        }.execute { res ->
            // If-Range needs a strong validator (RFC 9110): a weak ETag is skipped in favour of Last-Modified.
            val served = res.headers[HttpHeaders.ETag]?.takeUnless { it.startsWith("W/") } ?: res.headers[HttpHeaders.LastModified]
            val resumed = offset > 0 && res.status == HttpStatusCode.PartialContent
            if (offset > 0 && res.status == HttpStatusCode.RequestedRangeNotSatisfiable) return@execute null
            if (resumed) {
                val (start, _) = res.headers[HttpHeaders.ContentRange]?.let(::contentRange) ?: return@execute null
                // A server that ignores If-Range would splice two different feeds together.
                if (start != offset || (served != null && served != validator)) return@execute null
            } else if (res.status != HttpStatusCode.OK) {
                discardPart(part)
                throw IOException("HTTP ${res.status.value}")
            }
            val total = if (resumed) {
                res.headers[HttpHeaders.ContentRange]?.let(::contentRange)?.second ?: res.contentLength()?.let { offset + it }
            } else {
                res.contentLength()
            }
            val channel = res.bodyAsChannel()
            // A fresh body overwrites the partial: the validator goes first and is stored only once the file is
            // truncated, so a crash in between can never pair old bytes with the new file's validator.
            if (!resumed) sp.remove(KEY_PART_VALIDATOR)
            val done = (if (resumed) fs.appendingSink(part) else fs.sink(part)).buffer().use { out ->
                if (!resumed && served != null) sp.putString(KEY_PART_VALIDATOR, served)
                val buf = ByteArray(1 shl 16)
                var done = if (resumed) offset else 0L
                var lastReport = done
                if (total != null && total > 0) onProgress(done.toFloat() / total)
                while (true) {
                    // An IOException, not a cancellation: it must reach lastError like any other failure.
                    val n = withTimeoutOrNull(stallTimeout) { channel.readAvailable(buf, 0, buf.size) }
                        ?: throw IOException("download stalled")
                    if (n < 0) break
                    if (n == 0) continue
                    out.write(buf, 0, n)
                    // On disk as received: a kill keeps every byte for the resume, not just whole buffer segments.
                    out.flush()
                    done += n
                    if (done - lastReport > 512 * 1024) {
                        lastReport = done
                        onProgress(if (total != null && total > 0) done.toFloat() / total else null)
                    }
                }
                done
            }
            if (total != null && done != total) {
                discardPart(part)
                throw IOException("Download incomplete: $done of $total bytes")
            }
            done
        }

    /** `bytes <first>-<last>/<total or *>` → first byte and total size (null if unknown). */
    private fun contentRange(value: String): Pair<Long, Long?>? {
        val m = Regex("""bytes\s+(\d+)-\d+/(\d+|\*)""").matchEntire(value.trim()) ?: return null
        return m.groupValues[1].toLong() to m.groupValues[2].toLongOrNull()
    }

    companion object {
        const val DB_NAME = "timetable.db"
        private val CORRUPT_MARKERS = listOf("SQLITE_CORRUPT", "SQLITE_NOTADB", "malformed", "not a database")
        private const val KEY_FEED_SIZE = "feed_size"
        private const val KEY_CHECKED_AT = "checked_at"
        private const val KEY_REJECTED_SIZE = "rejected_size"
        private const val KEY_SHRINK_SIZE = "shrink_size"
        private const val KEY_SHRINK_REJECTS = "shrink_rejects"

        /** ETag (or Last-Modified) of the file `gtfs.zip.part` is a prefix of; absent means it cannot be resumed. */
        private const val KEY_PART_VALIDATOR = "part_validator"
        const val GTFS_URL = "https://gtfs.api.opendatahub.com/v1/dataset/sta-time-tables/raw"

        /** From this many days before the timetable's last day on, the server is checked daily (see [isStale]). */
        const val ENDING_SOON_DAYS = 10

        /** Less than a day, so a daily background job always finds the timetable due despite scheduling jitter. */
        private val DAILY_CHECK = 20.hours

        /** The timetable ends within [ENDING_SOON_DAYS] days of [today] (or has ended). */
        fun endsSoon(validTo: LocalDate?, today: LocalDate): Boolean =
            validTo != null && today.daysUntil(validTo) <= ENDING_SOON_DAYS
    }
}

/** A feed rejected only because it is much smaller than the current one. */
internal class ShrinkRejected(message: String) : FeedRejected(message)
