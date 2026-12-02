package app.postauto.widget

import app.postauto.core.Mode
import app.postauto.core.Source
import app.postauto.core.between
import app.postauto.core.plusMinutes
import app.postauto.data.Favorite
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

/** What a widget shows: departures from a stop, or connections from → to. */
data class WidgetTarget(val fromId: String, val fromName: String, val toId: String?, val toName: String?) {
    /** Identity for caching; names can change with the phone language. */
    val key: String get() = fromId + "|" + toId.orEmpty()

    companion object {
        fun of(f: Favorite) = WidgetTarget(f.from.id, f.from.name, f.to?.id, f.to?.name)
    }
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
) {
    val effective: LocalDateTime get() = estimated ?: planned
    val delayMinutes: Long? get() = estimated?.let { between(planned, it).inWholeMinutes }

    /** Still worth showing at [now]: until a minute after it actually leaves. */
    fun upcoming(now: LocalDateTime) = now < leavesBy

    val leavesBy: LocalDateTime get() = effective.plusMinutes(1)
}

/** The last successful load for one target. Kept in the widget's own state, so it survives process death. */
data class WidgetData(val targetKey: String, val rows: List<WidgetRow>, val source: Source, val fetchedAt: LocalDateTime) {

    fun upcoming(now: LocalDateTime): List<WidgetRow> = rows.filter { it.upcoming(now) }

    /** Live delays older than this are not trusted any more; the footer says so. */
    fun isStale(now: LocalDateTime) = source == Source.LIVE && between(fetchedAt, now) > STALE_AFTER

    /**
     * When the widget next looks different without new data: the next bus leaving, or live data turning stale.
     * Null if nothing will change.
     */
    fun nextChange(now: LocalDateTime): LocalDateTime? {
        val leave = upcoming(now).minOfOrNull { it.leavesBy }
        val stale = if (source == Source.LIVE) fetchedAt.plusMinutes(STALE_AFTER.inWholeMinutes).takeIf { it > now } else null
        return listOfNotNull(leave, stale).minOrNull()
    }

    /** Few buses left: worth fetching more at the next redraw rather than waiting for the periodic refresh. */
    fun runningLow(now: LocalDateTime) = upcoming(now).size < LOW_ROWS && between(fetchedAt, now) > 5.minutes

    fun encode(): String = JsonObject(
        mapOf(
            "k" to JsonPrimitive(targetKey),
            "s" to JsonPrimitive(source.name),
            "at" to JsonPrimitive(fetchedAt.toString()),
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
                        )
                    },
                    Source.valueOf(o["s"]!!.jsonPrimitive.content),
                    LocalDateTime.parse(o["at"]!!.jsonPrimitive.content),
                )
            }.getOrNull()
        }
    }
}
