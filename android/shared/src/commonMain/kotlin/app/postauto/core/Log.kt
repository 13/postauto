package app.postauto.core

import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

/** Writes to the platform log (logcat on Android, NSLog on iOS, stderr on the JVM). [level]: 'I', 'W' or 'E'. */
expect fun platformLog(level: Char, tag: String, message: String)

/** Diagnostic log line under the tag "app" (see [Log]). */
fun log(message: String) = Log.i("app", message)

/**
 * The last [capacity] log lines, in memory only, for "Send debug log". Thread-safe: workers, the UI and background
 * coroutines all write to it.
 */
class LogBuffer(private val capacity: Int = 300) {
    init {
        require(capacity > 0) { "capacity $capacity" }
    }

    private val lock = reentrantLock()
    private val ring = arrayOfNulls<String>(capacity)
    private var next = 0 // where the next line goes
    private var size = 0

    fun add(line: String) = lock.withLock {
        ring[next] = line
        next = (next + 1) % capacity
        if (size < capacity) size++
    }

    /** Oldest first. */
    fun lines(): List<String> = lock.withLock {
        val start = (next - size + capacity) % capacity
        List(size) { ring[(start + it) % capacity]!! }
    }

    fun clear() = lock.withLock {
        ring.fill(null)
        next = 0
        size = 0
    }
}

/**
 * App log: every line goes to the platform log and into an in-memory [buffer] the user can send from About. Lines
 * are [scrub]bed first, but callers must still not log personal data (station or place names, favourites, positions).
 */
object Log {
    val buffer = LogBuffer(300)

    fun i(tag: String, message: String) = write('I', tag, message)
    fun w(tag: String, message: String) = write('W', tag, message)
    fun e(tag: String, message: String) = write('E', tag, message)

    /** The buffered lines, oldest first. */
    fun lines(): List<String> = buffer.lines()

    private fun write(level: Char, tag: String, message: String) {
        val clean = scrub(message)
        platformLog(level, tag, clean)
        buffer.add(line(Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()), level, tag, clean))
    }

    /** "12-04 08:15:02.123 W realtime: …" */
    fun line(t: LocalDateTime, level: Char, tag: String, message: String): String {
        fun Int.d(n: Int = 2) = toString().padStart(n, '0')
        val time = "${t.month.number.d()}-${t.day.d()} ${t.hour.d()}:${t.minute.d()}:${t.second.d()}.${(t.nanosecond / 1_000_000).d(3)}"
        return "$time $level $tag: $message"
    }

    private val query = Regex("""(https?://[^\s?#]+)[?#][^\s)\]"']*""")
    private val coordinate = Regex("""-?\b\d{1,3}\.\d{4,}\b""")

    /**
     * Drops what may locate the user from exception texts: URL queries (searched names, coordinates, stop ids) and
     * anything shaped like a coordinate (a number with 4+ decimals).
     */
    fun scrub(message: String): String = message
        .replace(query) { it.groupValues[1] + "?…" }
        .replace(coordinate, "…")
}
