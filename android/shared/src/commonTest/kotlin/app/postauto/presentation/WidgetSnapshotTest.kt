package app.postauto.presentation

import app.postauto.core.Connection
import app.postauto.core.Departure
import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.Source
import app.postauto.core.Station
import app.postauto.core.StopTime
import app.postauto.core.plusMinutes
import app.postauto.data.Favorite
import app.postauto.data.LiveTime
import app.postauto.data.Reminder
import app.postauto.data.ReminderKind
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WidgetSnapshotTest {
    private val tirol = Station("it:1:10", "Dorf Tirol")
    private val meran = Station("it:1:20", "Meran")
    private val place = Station("place:1", "Home", kind = app.postauto.core.PlaceKind.ADDRESS)
    private val now = LocalDateTime(2026, 12, 4, 10, 0)
    private val rome = TimeZone.of("Europe/Rome")

    private fun dep(min: Long, line: String = "221", dest: String = "Meran", delay: Long? = null, tracked: Boolean = false) =
        Departure(now.plusMinutes(min), delay?.let { now.plusMinutes(min + it) }, line, Mode.BUS, dest, stationId = tirol.id, tracked = tracked)

    private fun epoch(t: LocalDateTime) = t.toInstant(rome).epochSeconds

    @Test fun firstFavouriteTheWidgetCanShowElseLastSearch() {
        val stop = Favorite(tirol, null)
        assertEquals(stop, widgetFavorite(listOf(Favorite(place, meran), stop), null))
        assertEquals(stop, widgetFavorite(emptyList(), stop))
        assertNull(widgetFavorite(emptyList(), Favorite(tirol, place)))
    }

    @Test fun departuresFromAMinuteAgoFilteredAndCapped() {
        val f = Favorite(tirol, null, lines = setOf(lineKey("221", "Meran")))
        val board = listOf(dep(-2), dep(0, delay = 1), dep(1, line = "222")) + (2L..20L).map { dep(it) }
        val s = widgetSnapshot(f, board, emptyList(), Source.LIVE, now, null, now)
        assertEquals("Dorf Tirol", s.title)
        assertEquals(WidgetSnapshot.ROWS, s.rows.size)
        assertEquals(now, s.rows.first().planned, "left a minute ago or later: still shown")
        assertTrue(s.rows.all { it.line == "221" }, "the favourite's line filter applies")
        assertEquals(1L, s.rows.first().delayMinutes)
        assertEquals(0L, s.rows[1].delayMinutes, "live board: no delay means on time")
    }

    @Test fun timetableRowsWithoutRealTimeHaveNoDelay() {
        val s = widgetSnapshot(Favorite(tirol, null), listOf(dep(5), dep(6, tracked = true)), emptyList(), Source.OFFLINE, now, null, now)
        assertNull(s.rows[0].delayMinutes)
        assertEquals(0L, s.rows[1].delayMinutes)
    }

    @Test fun connectionsUseTheFirstRideAndArrival() {
        val walk = Leg(null, Mode.WALK, "", StopTime(null, "Home", null, null, now.plusMinutes(3), null), StopTime(tirol.id, "Dorf Tirol", now.plusMinutes(8), null, null, null))
        val ride = Leg("221", Mode.BUS, "Meran", StopTime(tirol.id, "Dorf Tirol", null, null, now.plusMinutes(10), now.plusMinutes(12)), StopTime(meran.id, "Meran", now.plusMinutes(25), now.plusMinutes(27), null, null))
        val s = widgetSnapshot(Favorite(tirol, meran), emptyList(), listOf(Connection(listOf(walk, ride))), Source.LIVE, now, null, now)
        val row = s.rows.single()
        assertEquals("Dorf Tirol → Meran", s.title)
        assertEquals("221", row.line)
        assertEquals("Meran", row.text)
        assertEquals(now.plusMinutes(3), row.planned)
        assertEquals(now.plusMinutes(27), row.arrival)
        assertEquals(0L, row.delayMinutes, "the walk has no live time; the live ride makes it on time")
    }

    @Test fun jsonHasTheFieldsTheSwiftWidgetDecodes() {
        val s = widgetSnapshot(Favorite(tirol, null), listOf(dep(5, delay = 2), dep(9)), emptyList(), Source.LIVE, now, now.plusMinutes(-1), now)
        val o = Json.parseToJsonElement(s.json(rome)).jsonObject
        assertEquals(WidgetSnapshot.VERSION, o["version"]!!.jsonPrimitive.int)
        assertEquals("Dorf Tirol", o["title"]!!.jsonPrimitive.content)
        assertEquals(tirol.id, o["fromId"]!!.jsonPrimitive.content, "tapping the widget opens this board")
        assertEquals(JsonNull, o["toId"])
        assertEquals(true, o["live"]!!.jsonPrimitive.boolean)
        assertEquals(epoch(now), o["fetchedAt"]!!.jsonPrimitive.long)
        assertEquals(epoch(now.plusMinutes(-1)), o["delaysAt"]!!.jsonPrimitive.long)
        val rows = o["rows"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, rows.size)
        assertEquals("221", rows[0]["line"]!!.jsonPrimitive.content)
        assertEquals("Meran", rows[0]["text"]!!.jsonPrimitive.content)
        assertEquals(lineColorArgb("221", Mode.BUS) and 0xFFFFFFL, rows[0]["color"]!!.jsonPrimitive.long)
        assertEquals(epoch(now.plusMinutes(5)), rows[0]["planned"]!!.jsonPrimitive.long)
        assertEquals(epoch(now.plusMinutes(7)), rows[0]["expected"]!!.jsonPrimitive.long)
        assertEquals(JsonNull, rows[0]["arrival"])
        assertEquals(2, rows[0]["delay"]!!.jsonPrimitive.int)
        assertEquals(false, rows[0]["cancelled"]!!.jsonPrimitive.boolean)
        assertEquals(JsonNull, rows[1]["expected"])
    }

    @Test fun emptySnapshotHasNullsAndNoRows() {
        val o = Json.parseToJsonElement(WidgetSnapshot.EMPTY.json(rome)).jsonObject
        assertEquals(JsonNull, o["title"])
        assertEquals(JsonNull, o["fetchedAt"])
        assertEquals(false, o["live"]!!.jsonPrimitive.boolean)
        assertEquals(0, o["rows"]!!.jsonArray.size)
    }

    @Test fun bundleHasTheAutomaticChoiceTheChosenFavouritesAndTheChoices() {
        val stop = Favorite(tirol, null)
        val route = Favorite(tirol, meran)
        val auto = widgetSnapshot(stop, listOf(dep(5)), emptyList(), Source.LIVE, now, null, now)
        val chosen = widgetSnapshot(route, emptyList(), emptyList(), Source.OFFLINE, now, null, now)
        val o = Json.parseToJsonElement(WidgetBundle(auto, mapOf(route.key to chosen), listOf(stop, Favorite(place, meran), route)).json(rome)).jsonObject
        assertEquals(WidgetSnapshot.VERSION, o["version"]!!.jsonPrimitive.int)
        assertEquals("Dorf Tirol", o["auto"]!!.jsonObject["title"]!!.jsonPrimitive.content)
        val snapshot = o["snapshots"]!!.jsonObject[route.key]!!.jsonObject
        assertEquals("Dorf Tirol → Meran", snapshot["title"]!!.jsonPrimitive.content)
        assertEquals(meran.id, snapshot["toId"]!!.jsonPrimitive.content)
        val choices = o["favorites"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf(stop.key, route.key), choices.map { it["key"]!!.jsonPrimitive.content }, "a place cannot be shown: not offered")
        assertEquals("Dorf Tirol → Meran", choices[1]["title"]!!.jsonPrimitive.content)
    }

    // ---------------------------------------------------------------- Live Activities

    private val reminder = Reminder(tirol.id, "Dorf Tirol", "221", Mode.BUS, "Meran", now.plusMinutes(20))

    @Test fun rideActivitiesForDepartureRemindersUntilAMinuteAfterLeaving() {
        val late = reminder.copy(planned = now.plusMinutes(5), estimate = now.plusMinutes(8), line = "222")
        val gone = reminder.copy(planned = now.plusMinutes(-5), line = "223")
        val getOff = reminder.copy(kind = ReminderKind.ARRIVAL)
        val rides = rideActivities(listOf(reminder, late, gone, getOff), cancelled = setOf(reminder.key), now = now, zone = rome)
        assertEquals(listOf(late.key, reminder.key), rides.map { it.key }, "soonest first; departed and get-off alarms left out")
        assertEquals(3, rides[0].delayMinutes)
        assertEquals(epoch(now.plusMinutes(8)).toDouble(), rides[0].expected)
        assertEquals(epoch(now.plusMinutes(5)).toDouble(), rides[0].planned)
        assertTrue(rides[1].cancelled)
        assertEquals("Dorf Tirol", rides[1].stop)
        assertEquals(tirol.id, rides[1].stationId, "tapping the activity opens this stop's board")
        assertEquals(1, rideActivities(listOf(late), emptySet(), now.plusMinutes(8), rome).size, "still shown in the minute it leaves")
        assertEquals(0, rideActivities(listOf(late), emptySet(), now.plusMinutes(9), rome).size)
    }

    @Test fun liveTimesFromTheBoardMatchLineAndPlannedTime() {
        val board = listOf(
            Departure(now.plusMinutes(20), now.plusMinutes(24), "221", Mode.BUS, "Meran", stationId = tirol.id, tracked = true),
            Departure(now.plusMinutes(20), null, "222", Mode.BUS, "Meran", stationId = tirol.id),
        )
        val untracked = reminder.copy(line = "222")
        val elsewhere = reminder.copy(stationId = meran.id)
        val times = reminderLiveTimes(listOf(reminder, untracked, elsewhere), tirol.id, board)
        assertEquals(mapOf(reminder.key to LiveTime(now.plusMinutes(24), false)), times)
    }
}
