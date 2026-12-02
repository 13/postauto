package app.postauto.presentation

import app.postauto.core.Alert
import app.postauto.core.StopTime
import app.postauto.core.VehicleState
import app.postauto.core.VehicleStatus
import app.postauto.data.VehicleView
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RealtimeTextTest {
    private val now = LocalDateTime(2026, 12, 2, 10, 0)

    private fun vehicle(status: VehicleStatus, away: Int, at: LocalDateTime = now) =
        VehicleView(VehicleState("it:22021:1", 3, "Bozen", status, at), away)

    private fun alert(vararg periods: Pair<LocalDateTime?, LocalDateTime?>) =
        Alert("a", periods.toList(), emptySet(), emptySet(), "", emptyMap(), emptyMap())

    private fun stop(id: String?) = StopTime(id, "x", null, null, null, null)

    @Test
    fun platformChangeNeedsBoth() {
        assertTrue(platformChanged("3", "5"))
        assertFalse(platformChanged(null, "5"))
        assertFalse(platformChanged("3", null))
    }

    @Test
    fun vehicleLineKinds() {
        assertEquals(VehicleLine.STOPS_AWAY, vehicleLine(vehicle(VehicleStatus.STOPPED_AT, 2)))
        assertEquals(VehicleLine.AT, vehicleLine(vehicle(VehicleStatus.STOPPED_AT, 0)))
        assertEquals(VehicleLine.HEADING, vehicleLine(vehicle(VehicleStatus.IN_TRANSIT_TO, 0)))
        assertEquals(VehicleLine.HEADING, vehicleLine(vehicle(VehicleStatus.INCOMING_AT, -1)))
    }

    @Test
    fun positionAge() {
        assertFalse(positionIsOld(vehicle(VehicleStatus.STOPPED_AT, 0, LocalDateTime(2026, 12, 2, 9, 58)).state, now))
        assertTrue(positionIsOld(vehicle(VehicleStatus.STOPPED_AT, 0, LocalDateTime(2026, 12, 2, 9, 57)).state, now))
    }

    @Test
    fun stopIndexByStation() {
        val v = vehicle(VehicleStatus.STOPPED_AT, 0).state
        assertEquals(1, vehicleStopIndex(listOf(stop("a"), stop("it:22021:1"), stop(null)), v))
        assertNull(vehicleStopIndex(listOf(stop("a"), stop(null)), v))
    }

    @Test
    fun stopIndexBySequenceOnLoop() {
        // Loop trip: it:22021:1 (seq 2) → b (seq 3) → it:22021:1 (seq 4); the vehicle is at seq 4, the second visit.
        val v = VehicleState("it:22021:1", 4, "Bozen", VehicleStatus.STOPPED_AT, now)
        val stops = listOf(
            StopTime("it:22021:1", "x", null, null, null, null, seq = 2),
            StopTime("b", "x", null, null, null, null, seq = 3),
            StopTime("it:22021:1", "x", null, null, null, null, seq = 4),
        )
        assertEquals(2, vehicleStopIndex(stops, v))
        // Not in the list by sequence (before the boarding stop): no row, even though the station is listed.
        assertNull(vehicleStopIndex(stops, v.copy(seq = 1)))
    }

    @Test
    fun alertUntilWithin60Days() {
        assertEquals(LocalDate(2026, 12, 10), alertUntil(alert(null to LocalDateTime(2026, 12, 10, 8, 0)), now))
        assertEquals(LocalDate(2026, 12, 20), alertUntil(alert(null to LocalDateTime(2026, 12, 5, 8, 0), now to LocalDateTime(2026, 12, 20, 8, 0)), now))
        assertNull(alertUntil(alert(null to LocalDateTime(2027, 3, 1, 8, 0)), now))
        assertNull(alertUntil(alert(now to null), now))
        assertNull(alertUntil(alert(), now))
    }
}
