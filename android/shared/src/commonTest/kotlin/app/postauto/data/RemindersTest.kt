package app.postauto.data

import app.postauto.core.Mode
import app.postauto.core.nowLocal
import app.postauto.core.plusMinutes
import app.postauto.core.truncatedToMinutes
import com.russhwolf.settings.MapSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.datetime.LocalDateTime
import okio.Buffer
import okio.BufferedSource
import okio.Path
import okio.Path.Companion.toPath
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.Test

class RemindersTest {
    private class FakeAlarms : ReminderAlarms {
        val scheduled = mutableMapOf<String, LocalDateTime>()
        val withdrawn = mutableListOf<String>()
        val cancelled = mutableListOf<String>()
        val notified = mutableListOf<Pair<String, Boolean>>()
        /** Keys whose alarm the system still holds; the real ones lose theirs on a force-stop. */
        val held = mutableSetOf<String>()
        override val available = true
        override fun isScheduled(key: String) = key in held
        override fun schedule(key: String, at: LocalDateTime) { scheduled[key] = at }
        override fun cancel(key: String) { cancelled += key; scheduled.remove(key) }
        override suspend fun notify(r: Reminder, departure: LocalDateTime, cancelled: Boolean) { notified += r.key to cancelled }
        override fun withdraw(key: String) { withdrawn += key }
        override fun canNotify() = true
    }

    private val platform = object : Platform {
        override val dataDir: Path = "/nonexistent".toPath()
        override val cacheDir: Path = "/nonexistent".toPath()
        override fun settings(name: String) = MapSettings()
        override fun language() = "de"
        override fun isOnline() = false
        override fun bundledStations(): BufferedSource = Buffer().writeUtf8("station\tde\tit\tloc\n")
    }

    private val settings = MapSettings()
    private val alarms = FakeAlarms()
    private val repo = Repository(platform, TimetableStore(platform.dataDir, platform.cacheDir, MapSettings()))
    private fun reminders() = Reminders(settings, repo, alarms)

    private val dep = nowLocal().truncatedToMinutes().plusMinutes(60)
    private val r = Reminder("it:1:10", "Dorf Tirol, Busbahnhof", "221", Mode.BUS, "Meran", dep)

    /** iOS: a new live time moves the alarm of a reminder that has not rung yet (to the new time minus the lead). */
    @Test fun noteEstimateStoresTheLiveTimeAndMovesAnAlarmNotRungYet() {
        val list = reminders()
        list.add(r)
        assertTrue(list.noteEstimate(r.key, dep.plusMinutes(4)))
        assertEquals(dep.plusMinutes(4 - 5), alarms.scheduled[r.key])
        alarms.scheduled.clear()
        assertFalse(list.noteEstimate(r.key, dep.plusMinutes(4)), "same time again: no change")
        assertFalse(list.noteEstimate("other", dep), "unknown key")
        assertTrue(alarms.scheduled.isEmpty(), "no change: not moved")
        assertEquals(dep.plusMinutes(4), list.find(r.key)?.estimate)
        assertEquals(listOf(r.key), list.all().map { it.key })
    }

    /** The bus is earlier than the alarm's time: it rings now, never at a past time. */
    @Test fun noteEstimateEarlierThanTheLeadRingsNow() {
        val list = reminders()
        list.add(r)
        val now = dep.plusMinutes(-7) // the reminder rings at dep - 5
        assertTrue(list.noteEstimate(r.key, dep.plusMinutes(-3), now))
        assertEquals(now, alarms.scheduled[r.key])
    }

    /** Already rang (iOS keeps the reminder until it is pruned): a later delay must not ring it a second time. */
    @Test fun noteEstimateAfterTheReminderRangDoesNotMoveIt() {
        val list = reminders()
        list.add(r)
        alarms.scheduled.clear()
        val now = dep.plusMinutes(-2) // rang at dep - 5
        assertTrue(list.noteEstimate(r.key, dep.plusMinutes(6), now))
        assertEquals(dep.plusMinutes(6), list.find(r.key)?.estimate)
        assertTrue(alarms.scheduled.isEmpty())
    }

    /** Background refresh offline: no live answer, nothing changes (the timetable time stays). */
    @Test fun followLiveWithoutLiveDataChangesNothing() = kotlinx.coroutines.test.runTest {
        val soon = r.copy(planned = nowLocal().truncatedToMinutes().plusMinutes(30))
        val rem = reminders()
        rem.add(soon)
        alarms.scheduled.clear()
        assertFalse(rem.followLive())
        assertTrue(alarms.scheduled.isEmpty())
        assertTrue(alarms.notified.isEmpty())
        assertEquals(soon, rem.find(soon.key))
    }

    @Test fun addSchedulesCheckTenMinutesBeforeReminderTime() {
        reminders().add(r)
        assertEquals(dep.plusMinutes(-15), alarms.scheduled[r.key])
    }

    @Test fun pastRemindersPrunedOnReschedule() {
        val past = r.copy(planned = dep.plusMinutes(-120))
        val again = reminders()
        again.add(r); again.add(past)
        alarms.cancelled.clear()
        again.rescheduleAll()
        assertEquals(setOf(r.key), again.active.value)
        assertEquals(listOf(past.key), alarms.cancelled)
        assertEquals(setOf(r.key), reminders().active.value)
    }

    @Test fun remindersLongPastArePrunedWhenRemindersIsCreated() {
        val past = r.copy(planned = nowLocal().truncatedToMinutes().plusMinutes(-180))
        reminders().apply { add(r); add(past) }
        alarms.cancelled.clear()
        val fresh = reminders()
        assertEquals(setOf(r.key), fresh.active.value)
        assertEquals(listOf(past.key), alarms.cancelled)
        assertEquals(null, fresh.find(past.key))
    }

    /**
     * A late check alarm (inexact, or held back by Doze) may start a cold process well after the departure: the
     * construction-time prune must leave that reminder to its check(), which still notifies a delayed bus.
     */
    @Test fun reminderHalfAnHourPastSurvivesConstructionForItsLateCheck() {
        val late = r.copy(planned = nowLocal().truncatedToMinutes().plusMinutes(-30))
        reminders().add(late)
        alarms.cancelled.clear()
        val coldStart = reminders()
        assertEquals(setOf(late.key), coldStart.active.value)
        assertEquals(late, coldStart.find(late.key))
        assertEquals(emptyList(), alarms.cancelled)
    }

    @Test fun reminderDueDuringRebootIsKeptAndCheckedNow() {
        val recent = r.copy(planned = nowLocal().truncatedToMinutes().plusMinutes(-3))
        reminders().add(recent)
        val again = reminders()
        again.rescheduleAll()
        assertEquals(setOf(recent.key), again.active.value)
        assertTrue(alarms.scheduled.getValue(recent.key) <= nowLocal())
    }

    @Test fun laterLiveEstimateKeepsAReminderPastItsPlannedTime() {
        val delayed = r.copy(planned = dep.plusMinutes(-120), estimate = nowLocal().plusMinutes(5))
        reminders().add(delayed)
        val again = reminders()
        again.prunePast()
        assertEquals(setOf(delayed.key), again.active.value)
    }

    @Test fun survivesRestartAndCanBeRemoved() {
        reminders().add(r)
        val again = reminders()
        assertEquals(setOf(r.key), again.active.value)
        again.remove(r.key)
        assertTrue(reminders().active.value.isEmpty())
        assertEquals(listOf(r.key), alarms.withdrawn)
    }

    @Test fun findReturnsStoredReminderByKey() {
        reminders().add(r)
        assertEquals(r, reminders().find(r.key))
        assertEquals(null, reminders().find("it:1:10|999|2020-01-01T00:00"))
    }

    @Test fun legacyStringSetIsMigrated() {
        Reminders.migrateLegacy(settings, setOf(r.encode()))
        assertEquals(r, reminders().find(r.key))
    }

    @Test fun legacyMigrationNeverOverwritesCurrentList() {
        reminders().add(r)
        val other = r.copy(line = "201")
        Reminders.migrateLegacy(settings, setOf(other.encode()))
        assertEquals(r, reminders().find(r.key))
        assertEquals(null, reminders().find(other.key))
    }

    /** The alarm path: without live data a due reminder still fires (from the timetable) and is then done. */
    @Test fun checkOfDueReminderNotifiesAndForgets() = kotlinx.coroutines.test.runTest {
        val soon = r.copy(planned = nowLocal().truncatedToMinutes().plusMinutes(3))
        reminders().add(soon)
        reminders().check(soon.key)
        assertEquals(listOf(soon.key to false), alarms.notified)
        assertEquals(null, reminders().find(soon.key))
        assertFalse(soon.key in alarms.scheduled)
    }

    @Test fun checkOfEarlyReminderReschedulesWithoutNotifying() = kotlinx.coroutines.test.runTest {
        reminders().add(r)
        alarms.scheduled.clear()
        reminders().check(r.key)
        assertTrue(alarms.notified.isEmpty())
        assertTrue(r.key in alarms.scheduled)
        assertEquals(r.planned, reminders().find(r.key)?.planned)
    }

    /** The user removes the reminder while check() waits for EFA: the late answer must not notify. */
    @Test fun removedDuringCheckDoesNotNotify() = kotlinx.coroutines.test.runTest {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val slowHttp = HttpClient(MockEngine { started.complete(Unit); gate.await(); respond("boom", HttpStatusCode.InternalServerError) })
        val online = object : Platform by platform { override fun isOnline() = true }
        val slowRepo = Repository(online, TimetableStore(platform.dataDir, platform.cacheDir, MapSettings()), slowHttp)
        val rem = Reminders(settings, slowRepo, alarms)
        val soon = r.copy(planned = nowLocal().truncatedToMinutes().plusMinutes(3))
        rem.add(soon)
        // Real dispatcher: the 9 s live timeout must not run on the test's virtual clock.
        val check = async(Dispatchers.Default) { rem.check(soon.key) }
        started.await()
        rem.remove(soon.key)
        gate.complete(Unit)
        check.await()
        assertTrue(alarms.notified.isEmpty())
    }

    @Test fun restoreMissingReschedulesOnlyLostAlarms() {
        val a = r
        val b = r.copy(line = "201")
        val rem = reminders()
        rem.add(a); rem.add(b)
        alarms.scheduled.clear()
        alarms.held += a.key
        rem.restoreMissing()
        assertEquals(setOf(b.key), alarms.scheduled.keys)
    }

    @Test fun restoreMissingKeepsReminderWhoseLateCheckAlarmIsRunning() {
        val late = r.copy(planned = nowLocal().truncatedToMinutes().plusMinutes(-30))
        val rem = reminders()
        rem.add(late)
        rem.restoreMissing()
        assertTrue(rem.find(late.key) != null)
        assertEquals(setOf(late.key), rem.active.value)
    }

    @Test fun encodingRoundTrips() {
        val x = r.copy(estimate = dep.plusMinutes(7), destination = "Meran\tBahnhof")
        assertEquals(x.copy(destination = "Meran Bahnhof"), Reminder.decode(x.encode()))
    }

    /** A line stored before get-off alarms existed (8 fields, no kind) decodes as a departure reminder. */
    @Test fun oldFormatDecodesAsDeparture() {
        val old = "it:1:10\tDorf Tirol, Busbahnhof\t221\tBUS\tMeran\t2026-12-01T16:17\t5\t2026-12-01T16:21"
        val x = assertNotNull(Reminder.decode(old))
        assertEquals(ReminderKind.DEPARTURE, x.kind)
        assertEquals("it:1:10|221|2026-12-01T16:17", x.key)
        assertEquals(LocalDateTime(2026, 12, 1, 16, 21), x.estimate)
        assertEquals(null, x.boardId)
        // Even older lines without the estimate column.
        assertEquals(ReminderKind.DEPARTURE, Reminder.decode("it:1:10\tDorf Tirol\t221\tBUS\tMeran\t2026-12-01T16:17\t5")?.kind)
    }

    private val arrival = Reminder(
        "it:1:12", "Meran, Bahnhof", "221", Mode.BUS, "Meran", dep.plusMinutes(20), Reminder.ARRIVAL_LEAD_MINUTES,
        kind = ReminderKind.ARRIVAL, boardId = "it:1:10", boardPlanned = dep,
    )

    @Test fun arrivalRoundTripsAndHasItsOwnKey() {
        assertEquals(arrival, Reminder.decode(arrival.encode()))
        val sameStopDeparture = arrival.copy(kind = ReminderKind.DEPARTURE, boardId = null, boardPlanned = null)
        assertTrue(arrival.key != sameStopDeparture.key)
        // The first 8 fields are what an older app reads: still a valid (departure) line.
        assertEquals(8, arrival.encode().split('\t').take(8).size)
        assertEquals(sameStopDeparture.copy(), Reminder.decode(arrival.encode().split('\t').take(8).joinToString("\t")))
    }

    @Test fun arrivalSchedulesItsCheckFromTheLiveEstimate() {
        val late = arrival.copy(estimate = arrival.planned.plusMinutes(7))
        reminders().add(late)
        // remind at estimate − 2, checked 10 minutes before that
        assertEquals(late.planned.plusMinutes(7 - 2 - 10), alarms.scheduled[late.key])
    }

    /** Offline (no live arrival): a due get-off alarm fires from the timetable and is done. */
    @Test fun checkOfDueArrivalNotifies() = kotlinx.coroutines.test.runTest {
        val soon = arrival.copy(planned = nowLocal().truncatedToMinutes().plusMinutes(2), boardPlanned = nowLocal().truncatedToMinutes().plusMinutes(-20))
        reminders().add(soon)
        reminders().check(soon.key)
        assertEquals(listOf(soon.key to false), alarms.notified)
        assertEquals(null, reminders().find(soon.key))
    }
}
