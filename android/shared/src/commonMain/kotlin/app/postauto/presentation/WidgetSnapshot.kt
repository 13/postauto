package app.postauto.presentation

import app.postauto.core.Connection
import app.postauto.core.Departure
import app.postauto.core.Mode
import app.postauto.core.Source
import app.postauto.core.ZONE
import app.postauto.core.between
import app.postauto.core.plusMinutes
import app.postauto.data.Favorite
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What the iOS home-screen widget shows: the next departures (or connections) of the first favourite. The app writes
 * it as JSON into the App Group container; the widget extension does not link this framework and decodes the JSON
 * with Codable (`iosApp/Widgets/Snapshot.swift` — keep the field names in step). Times are seconds since 1970.
 */
data class WidgetSnapshot(
    /** "From → To", or the stop; null when there is nothing to show yet (no favourite, no search). */
    val title: String?,
    val source: Source?,
    /** When the data was loaded; null with no data. */
    val fetchedAt: LocalDateTime?,
    /** When backup delays applied to an offline timetable were published; null if none were. */
    val delaysAt: LocalDateTime?,
    val rows: List<SnapshotRow>,
) {
    fun json(zone: TimeZone = ZONE): String {
        fun time(t: LocalDateTime?): JsonElement = t?.let { JsonPrimitive(it.toInstant(zone).epochSeconds) } ?: JsonNull
        return JsonObject(
            mapOf(
                "version" to JsonPrimitive(VERSION),
                "title" to (title?.let { JsonPrimitive(it) } ?: JsonNull),
                "live" to JsonPrimitive(source == Source.LIVE),
                "fetchedAt" to time(fetchedAt),
                "delaysAt" to time(delaysAt),
                "rows" to JsonArray(
                    rows.map { r ->
                        JsonObject(
                            mapOf(
                                "line" to JsonPrimitive(r.line),
                                "color" to JsonPrimitive(lineColorArgb(r.line, r.mode) and 0xFFFFFFL),
                                "text" to JsonPrimitive(r.text),
                                "planned" to time(r.planned),
                                "expected" to time(r.estimated),
                                "arrival" to time(r.arrival),
                                "delay" to (r.delayMinutes?.let { JsonPrimitive(it) } ?: JsonNull),
                                "cancelled" to JsonPrimitive(r.cancelled),
                            ),
                        )
                    },
                ),
            ),
        ).toString()
    }

    companion object {
        /** Bumped when a field changes meaning; the widget ignores a snapshot of another version. */
        const val VERSION = 1

        /** Rows kept: the widget shows at most four, the rest keep it going while the app is not opened. */
        const val ROWS = 8

        val EMPTY = WidgetSnapshot(null, null, null, null, emptyList())
    }
}

/** One widget line: a departure, or a connection (its first ride, with the arrival). */
data class SnapshotRow(
    val planned: LocalDateTime,
    val estimated: LocalDateTime?,
    val arrival: LocalDateTime?,
    val line: String,
    val mode: Mode,
    /** Destination of a departure, or direction of a connection's first ride. */
    val text: String,
    val cancelled: Boolean,
    /** Minutes late (negative: early) when a live delay is known; null when only the timetable is known. */
    val delayMinutes: Long?,
) {
    val effective: LocalDateTime get() = estimated ?: planned
}

/** The widget's favourite, as on Android: the first favourite it can show, or else the last search. */
fun widgetFavorite(favorites: List<Favorite>, lastSearch: Favorite?): Favorite? =
    favorites.firstOrNull { it.fitsWidget } ?: lastSearch?.takeIf { it.fitsWidget }

/** "From → To", or the stop. */
fun Favorite.widgetTitle(): String = from.name + (to?.let { " → " + it.name } ?: "")

/**
 * The widget snapshot of favourite [f] from a loaded board: its departures (filtered by the favourite's lines) or
 * connections, from a minute ago on, at most [WidgetSnapshot.ROWS]. [live]: the delays are real-time (live board),
 * so a departure without one is on time.
 */
fun widgetSnapshot(
    f: Favorite,
    departures: List<Departure>,
    connections: List<Connection>,
    source: Source,
    fetchedAt: LocalDateTime,
    delaysAt: LocalDateTime?,
    now: LocalDateTime,
): WidgetSnapshot {
    val live = source == Source.LIVE
    val rows = if (f.to == null) {
        filterDepartures(departures, f.lines).map {
            SnapshotRow(
                it.planned, it.estimated, null, it.line, it.mode, it.destination, it.cancelled,
                if (live || it.tracked) it.delayMinutes ?: 0 else it.delayMinutes,
            )
        }
    } else {
        connections.mapNotNull { c ->
            val dep = c.departure.planned ?: return@mapNotNull null
            val ride = c.legs.firstOrNull { it.mode != Mode.WALK } ?: c.legs.first()
            val est = c.departure.estimated
            SnapshotRow(
                dep, est, c.arrival.estimated ?: c.arrival.planned, ride.line.orEmpty(), ride.mode, ride.direction, c.cancelled,
                est?.let { between(dep, it).inWholeMinutes } ?: if (live || ride.tracked) 0 else null,
            )
        }
    }
    // Like the Android widget: a row stays until a minute after it actually leaves.
    val upcoming = rows.filter { now < it.effective.plusMinutes(1) }.take(WidgetSnapshot.ROWS)
    return WidgetSnapshot(f.widgetTitle(), source, fetchedAt, delaysAt, upcoming)
}
