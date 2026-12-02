package app.postauto.presentation

import app.postauto.core.Alert
import app.postauto.core.StopTime
import app.postauto.core.VehicleState
import app.postauto.core.VehicleStatus
import app.postauto.core.between
import app.postauto.data.VehicleView
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

// Pure decisions behind the realtime texts, so they can be unit-tested without Compose.

/** The platform change is only worth showing when both the live and the scheduled platform are known. */
fun platformChanged(platform: String?, plannedPlatform: String?): Boolean = platform != null && plannedPlatform != null

enum class VehicleLine { STOPS_AWAY, AT, HEADING }

fun vehicleLine(v: VehicleView): VehicleLine = when {
    v.stopsAway > 0 -> VehicleLine.STOPS_AWAY
    v.state.status == VehicleStatus.STOPPED_AT -> VehicleLine.AT
    else -> VehicleLine.HEADING
}

/** Shows when the position was reported once it is older than two minutes. */
fun positionIsOld(state: VehicleState, now: LocalDateTime): Boolean = between(state.at, now) > 2.minutes

/**
 * Index of the stop-list row the vehicle belongs to; null when it is not in the list (e.g. before the boarding stop).
 * Matched by trip sequence when the list has one (a loop visits a station twice), else by station.
 */
fun vehicleStopIndex(stops: List<StopTime>, state: VehicleState): Int? {
    val bySeq = stops.any { it.seq != null }
    return stops.indexOfFirst { if (bySeq) it.seq == state.seq else it.stationId == state.stationGid }.takeIf { it >= 0 }
}

/** End date of an alert when it ends within 60 days from [now]; null for open or far-off ends. */
fun alertUntil(alert: Alert, now: LocalDateTime): LocalDate? {
    val end = alert.periods.mapNotNull { it.second }.maxOrNull() ?: return null
    return if (between(now, end) <= 60.days) end.date else null
}
