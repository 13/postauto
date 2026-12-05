package app.postauto.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.time.Duration

enum class Mode { BUS, TRAIN, CABLEWAY, WALK, OTHER }

enum class Source { LIVE, OFFLINE }

/** What a [Station] stands for: a stop, or a place that only the live planner (EFA) can route from or to. */
enum class PlaceKind { STOP, ADDRESS, POI, LOCATION }

/**
 * A station = all stop points sharing the id prefix `it:22021:<n>` (same id in GTFS and EFA). Also an address or POI
 * ([kind], id = EFA's id) or the current location (id = [hereId], built from [lat]/[lon]).
 */
data class Station(
    val id: String,
    val name: String,
    val altName: String = "",
    val locality: String = "",
    val kind: PlaceKind = PlaceKind.STOP,
    val lat: Double? = null,
    val lon: Double? = null,
) {
    /** Not a stop: no departure board, no offline timetable, connections from EFA only. */
    val isPlace: Boolean get() = kind != PlaceKind.STOP

    companion object {
        /** The current location as a place named [name] (the UI's "Current location"); never saved. */
        fun here(lat: Double, lon: Double, name: String) =
            Station(hereId(lat, lon), name, kind = PlaceKind.LOCATION, lat = lat, lon = lon)

        /**
         * EFA's coordinate input (`type=coord`), longitude first; 5 decimals ≈ 1 m. Used as the id so the request
         * needs nothing but the id, like every other end of a trip request.
         */
        fun hereId(lat: Double, lon: Double) = "coord:${round5(lon)}:${round5(lat)}:WGS84[dd.ddddd]"

        private fun round5(v: Double) = (kotlin.math.round(v * 100_000) / 100_000).toString()
    }
}

data class StopTime(
    val stationId: String?,
    val name: String,
    val arrPlanned: LocalDateTime?,
    val arrEstimated: LocalDateTime?,
    val depPlanned: LocalDateTime?,
    val depEstimated: LocalDateTime?,
    val platform: String? = null,
    val plannedPlatform: String? = null,
    /** Stop sequence within its timetable trip (stop lists from the offline timetable); null when unknown. */
    val seq: Int? = null,
    /** WGS84 position (timetable station, or EFA's stop point); null when unknown. */
    val lat: Double? = null,
    val lon: Double? = null,
) {
    val planned: LocalDateTime? get() = depPlanned ?: arrPlanned
    val estimated: LocalDateTime? get() = depEstimated ?: arrEstimated
}

/** Reference to a trip in the offline timetable, used to load its stops on demand. */
data class OfflineTripRef(val trip: Int, val serviceDay: LocalDate, val fromSeq: Int, val toSeq: Int?)

/** One stop of a whole timetable trip; [planned] is departure, else arrival. */
/** One station of a whole timetable trip, with its WGS84 position when known ([lat], [lon]). */
data class TripStation(
    val seq: Int,
    val stationGid: String,
    val name: String,
    val planned: LocalDateTime,
    val lat: Double? = null,
    val lon: Double? = null,
)

data class Departure(
    val planned: LocalDateTime,
    val estimated: LocalDateTime?,
    val line: String,
    val mode: Mode,
    val destination: String,
    val platform: String? = null,
    val cancelled: Boolean = false,
    val stationId: String,
    val offlineRef: OfflineTripRef? = null,
    /** True when the live feed controls this departure, so a missing delay means on time rather than unknown. */
    val tracked: Boolean = false,
    /** Scheduled platform when the live platform differs. */
    val plannedPlatform: String? = null,
    /** The trip is wheelchair accessible (true), is not (false), or nobody says (null). */
    val wheelchair: Boolean? = null,
    /** Bikes may be taken along (true), may not (false), or nobody says (null). */
    val bikes: Boolean? = null,
    /** During a strike: part of the guaranteed minimum service or not; null = no badge (see [Strike]). */
    val strike: StrikeStatus? = null,
    /**
     * EFA's ids of this run, for its street geometry ([EfaClient.tripPath]): line ("apb:01M01: :H:26a"), trip code
     * within the line, and the stop point it leaves from ("it:22021:2014:0:535"). Null on timetable departures.
     */
    val lineId: String? = null,
    val tripCode: String? = null,
    val stopPointId: String? = null,
) {
    val delayMinutes: Long? get() = estimated?.let { between(planned, it).inWholeMinutes }
    val effective: LocalDateTime get() = estimated ?: planned
}

data class Leg(
    val line: String?,
    val mode: Mode,
    val direction: String,
    val from: StopTime,
    val to: StopTime,
    val stops: List<StopTime> = emptyList(),
    val cancelled: Boolean = false,
    val offlineRef: OfflineTripRef? = null,
    val tracked: Boolean = false,
    /** As [Departure.wheelchair]. */
    val wheelchair: Boolean? = null,
    /** As [Departure.bikes]. */
    val bikes: Boolean? = null,
    /** As [Departure.strike]. */
    val strike: StrikeStatus? = null,
    /** The way the ride takes along the streets or rails, as [lat, lon] pairs (EFA journeys); empty when unknown. */
    val path: List<Pair<Double, Double>> = emptyList(),
    /** Length in metres as EFA gives it (walks); null when unknown. */
    val meters: Int? = null,
)

/**
 * GTFS `wheelchair_accessible` and `bikes_allowed` of a trip (true yes, false no, null unknown), stored by
 * [GtfsImporter] in one small integer: wheelchair in bits 0–1, bikes in bits 2–3, each the GTFS value 0, 1 or 2.
 */
data class TripAccess(val wheelchair: Boolean? = null, val bikes: Boolean? = null) {
    companion object {
        val UNKNOWN = TripAccess()

        /** Packs the two GTFS fields (blank or anything but 1/2 = unknown). */
        fun encode(wheelchair: String, bikes: String): Int = code(wheelchair) or (code(bikes) shl 2)

        fun decode(v: Int?): TripAccess =
            if (v == null) UNKNOWN else TripAccess(yesNo(v and 3), yesNo((v shr 2) and 3))

        private fun code(s: String) = when (s.trim()) { "1" -> 1; "2" -> 2; else -> 0 }

        private fun yesNo(c: Int) = when (c) { 1 -> true; 2 -> false; else -> null }
    }
}

data class Connection(val legs: List<Leg>) {
    private val rides get() = legs.filter { it.mode != Mode.WALK }
    val departure: StopTime get() = legs.first().from
    val arrival: StopTime get() = legs.last().to
    val transfers: Int get() = (rides.size - 1).coerceAtLeast(0)
    val cancelled: Boolean get() = legs.any { it.cancelled }

    /**
     * The strike badge of the whole journey: MAY_BE_CANCELLED when any ride may be, GUARANTEED when the rides the strike
     * concerns all are, null when it concerns none (or the journey is cancelled).
     */
    val strike: StrikeStatus?
        get() = when {
            cancelled -> null
            rides.any { it.strike == StrikeStatus.MAY_BE_CANCELLED } -> StrikeStatus.MAY_BE_CANCELLED
            rides.any { it.strike == StrikeStatus.GUARANTEED } -> StrikeStatus.GUARANTEED
            else -> null
        }
    val duration: Duration?
        get() {
            val d = departure.planned ?: return null
            val a = arrival.planned ?: return null
            return between(d, a)
        }
}

/**
 * A service notice (diversion, strike, closed stop …) and the lines it was attached to. [alertIds]: the GTFS-RT
 * service alerts it is made from (EFA's info id names them). [validity]: when it applies, as periods with open
 * (null) ends; null = unknown, so it applies at any time (see [withValidity]).
 */
data class Notice(
    val title: String,
    val text: String,
    val lines: List<String>,
    val alertIds: List<String> = emptyList(),
    val validity: List<Pair<LocalDateTime?, LocalDateTime?>>? = null,
)

/** Live result plus the notices that came with it. */
data class Live<T>(val items: List<T>, val notices: List<Notice>)
