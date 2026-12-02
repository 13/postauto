package app.postauto.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.time.Duration

enum class Mode { BUS, TRAIN, CABLEWAY, WALK, OTHER }

enum class Source { LIVE, OFFLINE }

/** A station = all stop points sharing the id prefix `it:22021:<n>` (same id in GTFS and EFA). */
data class Station(
    val id: String,
    val name: String,
    val altName: String = "",
    val locality: String = "",
)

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
) {
    val planned: LocalDateTime? get() = depPlanned ?: arrPlanned
    val estimated: LocalDateTime? get() = depEstimated ?: arrEstimated
}

/** Reference to a trip in the offline timetable, used to load its stops on demand. */
data class OfflineTripRef(val trip: Int, val serviceDay: LocalDate, val fromSeq: Int, val toSeq: Int?)

/** One stop of a whole timetable trip; [planned] is departure, else arrival. */
data class TripStation(val seq: Int, val stationGid: String, val name: String, val planned: LocalDateTime)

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
)

data class Connection(val legs: List<Leg>) {
    private val rides get() = legs.filter { it.mode != Mode.WALK }
    val departure: StopTime get() = legs.first().from
    val arrival: StopTime get() = legs.last().to
    val transfers: Int get() = (rides.size - 1).coerceAtLeast(0)
    val cancelled: Boolean get() = legs.any { it.cancelled }
    val duration: Duration?
        get() {
            val d = departure.planned ?: return null
            val a = arrival.planned ?: return null
            return between(d, a)
        }
}

/** A service notice (diversion, strike, closed stop …) and the lines it was attached to. */
data class Notice(val title: String, val text: String, val lines: List<String>)

/** Live result plus the notices that came with it. */
data class Live<T>(val items: List<T>, val notices: List<Notice>)
