package app.postauto.widget

import app.postauto.core.Departure
import app.postauto.core.Mode
import app.postauto.core.Source
import app.postauto.core.between
import app.postauto.core.plusMinutes
import app.postauto.data.Favorite
import app.postauto.presentation.filterDepartures
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration.Companion.minutes

/**
 * What a widget shows: departures from a stop, or connections from → to. [lines]: the departure board's line filter
 * (`lineKey`s, empty = all), taken from the favourite or last search; connections are not filtered.
 */
data class WidgetTarget(
    val fromId: String,
    val fromName: String,
    val toId: String?,
    val toName: String?,
    val lines: Set<String> = emptySet(),
) {
    /** Which stop or route this is (the widget's choice); names can change with the phone language. */
    val key: String get() = fromId + "|" + toId.orEmpty()

    /** Identity of the loaded rows: a changed filter needs new rows. Unfiltered it is [key], as before filters existed. */
    val dataKey: String get() = if (lines.isEmpty()) key else key + "|" + lines.sorted().joinToString(",")

    /** Departures fetched per load: more with a filter, so a few rows are left after filtering. */
    val fetchLimit: Int get() = if (lines.isEmpty()) ROWS else FILTERED_FETCH

    companion object {
        /** Rows kept per load. */
        const val ROWS = 16
        const val FILTERED_FETCH = 60

        fun of(f: Favorite) = WidgetTarget(f.from.id, f.from.name, f.to?.id, f.to?.name, if (f.to == null) f.lines else emptySet())
    }
}

/** The automatic choice: the first favourite the widget can show, or else the last search if it can. */
internal fun automaticTarget(favorites: List<Favorite>, lastSearch: Favorite?): WidgetTarget? =
    (favorites.firstOrNull { it.fitsWidget } ?: lastSearch?.takeIf { it.fitsWidget })?.let(WidgetTarget::of)

/** The widget rows of a departure board for [t]: filtered like the app's board (shared filter), at most [WidgetTarget.ROWS]. */
internal fun departureRows(t: WidgetTarget, departures: List<Departure>): List<WidgetRow> =
    filterDepartures(departures, t.lines).take(WidgetTarget.ROWS).map {
        WidgetRow(it.planned, it.estimated, null, it.line, it.mode, it.destination, it.cancelled, tracked = it.tracked)
    }

/** One line in the widget: a departure, or a connection with its arrival time. */
data class WidgetRow(
    val planned: LocalDateTime,
    val estimated: LocalDateTime?,
    val arrival: LocalDateTime?,
    val line: String,
    val mode: Mode,
    /** Destination of a departure, or direction of a connection's first ride. */
    val text: String,
    val cancelled: Boolean,
    val transfers: Int = 0,
    /** This row carries a real-time delay (live board, or a backup delay on the timetable). */
    val tracked: Boolean = false,
) {
    val effective: LocalDateTime get() = estimated ?: planned
    val delayMinutes: Long? get() = estimated?.let { between(planned, it).inWholeMinutes }

    /** Still worth showing at [now]: until a minute after it actually leaves. */
    fun upcoming(now: LocalDateTime) = now < leavesBy

    val leavesBy: LocalDateTime get() = effective.plusMinutes(1)
}

/** The last successful load for one target. Kept in the widget's own state, so it survives process death. */
data class WidgetData(val targetKey: String, val rows: List<WidgetRow>, val source: Source,
    val fetchedAt: LocalDateTime,
    /** When the backup delays applied to an offline timetable were published; null if none were. */
    val delaysAt: LocalDateTime? = null,
) {

    /** When the delays shown were current: the fetch time of live data, or of backup delays on the timetable. */
    val delaysFrom: LocalDateTime? get() = if (source == Source.LIVE) fetchedAt else delaysAt

    fun upcoming(now: LocalDateTime): List<WidgetRow> = rows.filter { it.upcoming(now) }

    /** Live delays older than this are not trusted any more; the footer says so. */
    fun isStale(now: LocalDateTime) = delaysFrom?.let { between(it, now) > STALE_AFTER } == true

    /**
     * When the widget next looks different without new data: the next bus leaving, or live data turning stale.
     * Null if nothing will change.
     */
    fun nextChange(now: LocalDateTime): LocalDateTime? {
        val leave = upcoming(now).minOfOrNull { it.leavesBy }
        val stale = delaysFrom?.plusMinutes(STALE_AFTER.inWholeMinutes)?.takeIf { it > now }
        return listOfNotNull(leave, stale).minOrNull()
    }

    /** Few buses left: worth fetching more at the next redraw rather than waiting for the periodic refresh. */
    fun runningLow(now: LocalDateTime): Boolean {
        val left = upcoming(now).size
        // An empty or short board is a quiet stop, not a reason to fetch again: only rows that departed count.
        return left < LOW_ROWS && left < rows.size && between(fetchedAt, now) > 5.minutes
    }

    fun encode(): String = JsonObject(
        mapOf(
            "k" to JsonPrimitive(targetKey),
            "s" to JsonPrimitive(source.name),
            "at" to JsonPrimitive(fetchedAt.toString()),
            "d" to (delaysAt?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
            "r" to JsonArray(
                rows.map { r ->
                    JsonObject(
                        mapOf(
                            "p" to JsonPrimitive(r.planned.toString()),
                            "e" to (r.estimated?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
                            "a" to (r.arrival?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
                            "l" to JsonPrimitive(r.line),
                            "m" to JsonPrimitive(r.mode.name),
                            "t" to JsonPrimitive(r.text),
                            "c" to JsonPrimitive(r.cancelled),
                            "x" to JsonPrimitive(r.transfers),
                            "tr" to JsonPrimitive(r.tracked),
                        ),
                    )
                },
            ),
        ),
    ).toString()

    companion object {
        val STALE_AFTER = 30.minutes
        const val LOW_ROWS = 3

        /** Null for missing or unreadable data (e.g. written by an older version). */
        fun decode(s: String?): WidgetData? = s?.let {
            runCatching {
                val o = Json.parseToJsonElement(it).jsonObject
                WidgetData(
                    o["k"]!!.jsonPrimitive.content,
                    o["r"]!!.jsonArray.map { e ->
                        val r = e.jsonObject
                        WidgetRow(
                            LocalDateTime.parse(r["p"]!!.jsonPrimitive.content),
                            r["e"]?.jsonPrimitive?.contentOrNull?.let(LocalDateTime::parse),
                            r["a"]?.jsonPrimitive?.contentOrNull?.let(LocalDateTime::parse),
                            r["l"]!!.jsonPrimitive.content,
                            Mode.valueOf(r["m"]!!.jsonPrimitive.content),
                            r["t"]!!.jsonPrimitive.content,
                            r["c"]!!.jsonPrimitive.boolean,
                            r["x"]?.jsonPrimitive?.int ?: 0,
                            r["tr"]?.jsonPrimitive?.boolean ?: false,
                        )
                    },
                    Source.valueOf(o["s"]!!.jsonPrimitive.content),
                    LocalDateTime.parse(o["at"]!!.jsonPrimitive.content),
                    o["d"]?.jsonPrimitive?.contentOrNull?.let(LocalDateTime::parse),
                )
            }.getOrNull()
        }
    }
}

/**
 * The periodic refresh only hits the network while the screen is on, or when nothing was fetched for an hour,
 * so the first glance after a night is not hours stale. [lastFetchAgeMin] is null if never fetched.
 */
internal fun shouldFetchLive(interactive: Boolean, lastFetchAgeMin: Long?): Boolean =
    interactive || lastFetchAgeMin == null || lastFetchAgeMin >= 60

/**
 * Whether a redraw should start a fetch for one widget: nothing shown yet, or running low and [shouldFetchLive]
 * agrees (screen on, or the last fetch is an hour old), so quiet stops are not polled all night.
 */
internal fun needsLoad(data: WidgetData?, target: WidgetTarget?, loading: Boolean, interactive: Boolean, now: LocalDateTime): Boolean =
    target != null && !loading && (data == null ||
        (data.runningLow(now) && shouldFetchLive(interactive, between(data.fetchedAt, now).inWholeMinutes)))

/**
 * When a widget's spinner runs out ([WidgetKeys.LOADING_TIMEOUT_MS] after [loadingSinceMs]), so the ticker redraws it
 * then: the expiry is only seen when the widget is drawn, and a load that never stores a result (lost or dead with its
 * process) would otherwise spin until the next bus leaves, at a quiet stop all night. Null if no spinner will expire.
 */
internal fun loadingEndsAt(loadingSinceMs: Long?, nowMs: Long): Long? =
    loadingSinceMs?.plus(WidgetKeys.LOADING_TIMEOUT_MS)?.takeIf { it > nowMs }
