package app.postauto.data

import app.postauto.core.Alert
import app.postauto.core.GtfsRtParser
import app.postauto.core.IO
import app.postauto.core.RealtimeClient
import app.postauto.core.between
import app.postauto.core.log
import app.postauto.core.nowLocal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDateTime
import okio.FileSystem
import okio.Path
import kotlin.time.Duration.Companion.minutes

/**
 * Service alerts kept on the device so offline boards and the stop picker can show them.
 * The raw service-alerts body is saved as `alerts.json`; its fetch time goes into the sidecar `alerts.fetched`.
 */
class AlertStore(
    private val dir: Path,
    private val fs: FileSystem,
    private val client: RealtimeClient,
    private val clock: () -> LocalDateTime = ::nowLocal,
) {
    private val file = dir / "alerts.json"
    private val stampFile = dir / "alerts.fetched"
    private val mutex = Mutex()

    private val _alerts = MutableStateFlow(load())
    val alerts: StateFlow<List<Alert>> = _alerts.asStateFlow()

    private fun load(): List<Alert> = try {
        if (fs.exists(file)) parse(fs.read(file) { readUtf8() }) else emptyList()
    } catch (e: Exception) {
        log("alerts: stored file unreadable (${e.message})")
        emptyList()
    }

    /** Parsed alerts without the ones that have ended. */
    private fun parse(body: String): List<Alert> {
        val now = clock()
        return GtfsRtParser.alerts(body).items.filter { a ->
            a.periods.isEmpty() || a.periods.any { (_, end) -> end == null || end >= now }
        }
    }

    private fun fetchedAt(): LocalDateTime? = try {
        if (fs.exists(stampFile)) LocalDateTime.parse(fs.read(stampFile) { readUtf8() }.trim()) else null
    } catch (e: Exception) {
        null
    }

    /** Fetches the alerts when online and the stored copy is older than an hour. Never throws (except cancellation). */
    suspend fun refreshIfOld(online: Boolean) {
        if (!online) return
        try {
            mutex.withLock {
                withContext(IO) {
                    val last = fetchedAt()
                    val now = clock()
                    // A fetch time in the future (clock changed) counts as old.
                    if (last != null && last <= now && between(last, now) < MAX_AGE) return@withContext
                    val body = client.alertsRaw()
                    val parsed = parse(body) // a malformed body throws before anything is replaced
                    fs.createDirectories(dir)
                    writeAtomically(file, body)
                    writeAtomically(stampFile, now.toString())
                    _alerts.value = parsed
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("alerts: refresh failed (${e.message})")
        }
    }

    private fun writeAtomically(target: Path, text: String) {
        val tmp = target.parent!! / "${target.name}.tmp"
        fs.write(tmp) { writeUtf8(text) }
        fs.atomicMove(tmp, target)
    }

    private companion object {
        val MAX_AGE = 60.minutes
    }
}
