package app.postauto.data

import app.postauto.core.Alert
import app.postauto.core.GtfsRtParser
import app.postauto.core.IO
import app.postauto.core.RealtimeClient
import app.postauto.core.between
import app.postauto.core.Log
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

    /** When the last fetch failed; no new attempt for [RETRY_AFTER_FAILURE]. In memory only. */
    private var failedAt: LocalDateTime? = null

    /** Empty until [load] has read the stored copy (kept off the thread that builds the app graph). */
    private val _alerts = MutableStateFlow<List<Alert>>(emptyList())
    val alerts: StateFlow<List<Alert>> = _alerts.asStateFlow()

    /** Reads the stored alerts. Never throws (except cancellation). */
    suspend fun load() {
        mutex.withLock {
            withContext(IO) {
                try {
                    if (fs.exists(file)) _alerts.value = parse(fs.read(file) { readUtf8() })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("alerts", "stored file unreadable (${e.message})")
                }
            }
        }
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

    /**
     * Fetches the alerts when online and the stored copy is older than [maxAge] (default an hour; the background
     * disruption check asks for a fresher copy). Never throws (except cancellation).
     */
    suspend fun refreshIfOld(online: Boolean, maxAge: kotlin.time.Duration = MAX_AGE) {
        if (!online) return
        try {
            mutex.withLock {
                withContext(IO) {
                    val now = clock()
                    // A time in the future (clock changed) counts as old.
                    fun recent(t: LocalDateTime?, age: kotlin.time.Duration) = t != null && t <= now && between(t, now) < age
                    if (recent(fetchedAt(), maxAge) || recent(failedAt, RETRY_AFTER_FAILURE)) return@withContext
                    failedAt = now // cleared below on success
                    val body = client.alertsRaw()
                    val parsed = parse(body) // a malformed body throws before anything is replaced
                    fs.createDirectories(dir)
                    writeAtomically(file, body)
                    writeAtomically(stampFile, now.toString())
                    _alerts.value = parsed
                    failedAt = null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("alerts", "refresh failed: ${e::class.simpleName}: ${e.message}")
        }
    }

    private fun writeAtomically(target: Path, text: String) {
        val tmp = target.parent!! / "${target.name}.tmp"
        fs.write(tmp) { writeUtf8(text) }
        fs.atomicMove(tmp, target)
    }

    private companion object {
        val MAX_AGE = 60.minutes
        val RETRY_AFTER_FAILURE = 10.minutes
    }
}
