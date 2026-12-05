package app.postauto.data

import app.postauto.core.Mode
import app.postauto.core.ReminderPlan
import app.postauto.core.minusMinutes
import app.postauto.core.Log
import app.postauto.core.nowLocal
import app.postauto.core.plusMinutes
import app.postauto.core.toLocalTime
import com.russhwolf.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDateTime
import app.postauto.presentation.reminderTime

/** What a reminder is about: leaving from a stop, or getting off at one ("get-off alarm"). */
enum class ReminderKind { DEPARTURE, ARRIVAL }

/**
 * "Remind me before this departure", or for [ReminderKind.ARRIVAL] "alert me before I get off": [stationId],
 * [planned] and [estimate] are then the stop where the rider gets off and the arrival there, and [boardId] /
 * [boardPlanned] (where and when the ride started) identify the trip for live data.
 */
data class Reminder(
    val stationId: String,
    val stationName: String,
    val line: String,
    val mode: Mode,
    val destination: String,
    val planned: LocalDateTime,
    val leadMinutes: Int = LEAD_MINUTES,
    /** Last live time seen (departure, or arrival); used when a later check cannot reach live data. */
    val estimate: LocalDateTime? = null,
    val kind: ReminderKind = ReminderKind.DEPARTURE,
    val boardId: String? = null,
    val boardPlanned: LocalDateTime? = null,
) {
    /** Departures keep their 0.x key; a get-off alarm for the same stop and time is a different reminder. */
    val key: String get() = (if (kind == ReminderKind.ARRIVAL) "arr|" else "") + "$stationId|$line|$planned"

    /** One tab-separated line; fields after the 8th are new, so old lines (and old apps reading new ones) still decode. */
    fun encode() = listOf(
        stationId, stationName, line, mode.name, destination, planned.toString(), leadMinutes.toString(), estimate?.toString().orEmpty(),
        kind.name, boardId.orEmpty(), boardPlanned?.toString().orEmpty(),
    ).joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }

    companion object {
        const val LEAD_MINUTES = 5
        /** A get-off alarm comes this long before the (live) arrival. */
        const val ARRIVAL_LEAD_MINUTES = 2

        fun decode(s: String): Reminder? = runCatching {
            val p = s.split('\t')
            fun opt(i: Int) = p.getOrNull(i)?.takeIf { it.isNotBlank() }
            Reminder(
                p[0], p[1], p[2], Mode.valueOf(p[3]), p[4], LocalDateTime.parse(p[5]), p[6].toInt(),
                opt(7)?.let(LocalDateTime::parse),
                // Missing (stored before get-off alarms): a departure reminder.
                opt(8)?.let(ReminderKind::valueOf) ?: ReminderKind.DEPARTURE,
                opt(9),
                opt(10)?.let(LocalDateTime::parse),
            )
        }.getOrNull()
    }
}

/** A live time for a reminder: when the bus actually leaves or arrives, and whether the trip is cancelled. */
data class LiveTime(val at: LocalDateTime, val cancelled: Boolean)

/**
 * Stores reminders and decides what happens at each alarm: a check some minutes before (live delay), then the
 * notification. The platform ([ReminderAlarms]) only wakes us up and shows notifications.
 */
class Reminders(private val sp: Settings, private val repo: Repository, val alarms: ReminderAlarms) {
    private val _active = MutableStateFlow(load().map { it.key }.toSet())
    val active: StateFlow<Set<String>> = _active.asStateFlow()

    /**
     * Runs on every platform at app start, so finished reminders (e.g. on iOS, which has no boot hook) don't pile up.
     * With a long grace: this process may have been started by a check alarm that came late (inexact, or Doze), and
     * that reminder must survive until its check() has seen whether the bus is running late.
     */
    init { prunePast(graceMinutes = COLD_START_GRACE_MINUTES) }

    val available: Boolean get() = alarms.available

    /** One reminder per line, so the list survives in any key/value store. */
    private fun load(): List<Reminder> = sp.getString(KEY, "").lines().filter { it.isNotBlank() }.mapNotNull(Reminder::decode)

    private fun save(list: List<Reminder>) {
        sp.putString(KEY, list.joinToString("\n") { it.encode() })
        _active.value = list.map { it.key }.toSet()
    }

    fun canNotify(): Boolean = alarms.canNotify()

    fun find(key: String): Reminder? = load().firstOrNull { it.key == key }

    fun all(): List<Reminder> = load()

    /**
     * iOS: a newer live time for reminder [key] (the board on screen, or [followLive] in the background). Stores it as
     * [Reminder.estimate] and, if the reminder has not rung yet, moves its alarm: iOS posts its notification at the new
     * time minus the lead, or now if that is past. One that already rang is not moved, so it never rings twice.
     * True if the estimate changed. Main thread, like the reminder toggles.
     */
    fun noteEstimate(key: String, at: LocalDateTime, now: LocalDateTime = nowLocal()): Boolean {
        val list = load()
        val r = list.firstOrNull { it.key == key } ?: return false
        if (r.estimate == at) return false
        val updated = r.copy(estimate = at)
        save(list.map { if (it.key == key) updated else it })
        if (reminderTime(r) > now) alarms.schedule(key, maxOf(now, reminderTime(updated)))
        return true
    }

    /**
     * iOS background refresh (no alarm can wake the app): live data for the reminders that have not rung yet and ring
     * within [horizonMinutes], soonest first, at most [max] (a run has about 30 seconds). A new live time moves the
     * notification ([noteEstimate]); a cancelled departure is notified now and the reminder is done. No live answer
     * changes nothing. Not [check]: it ends a reminder once notified, which on iOS would also end its Live Activity
     * minutes before the departure. True if any reminder changed. Main thread.
     */
    suspend fun followLive(now: LocalDateTime = nowLocal(), horizonMinutes: Long = 90, max: Int = 3): Boolean {
        val due = load().filter { reminderTime(it) > now && reminderTime(it) <= now.plusMinutes(horizonMinutes) }
            .sortedBy { reminderTime(it) }
            .take(max)
        var changed = false
        for (asked in due) {
            val live = liveTime(asked) ?: continue
            // The user may have removed it while we waited for the network.
            val r = find(asked.key) ?: continue
            if (live.cancelled && r.kind == ReminderKind.DEPARTURE) {
                alarms.notify(r, r.planned, cancelled = true)
                forget(r.key)
                changed = true
            } else if (noteEstimate(r.key, live.at, nowLocal())) {
                changed = true
            }
        }
        return changed
    }

    fun add(r: Reminder) {
        save(load().filter { it.key != r.key } + r)
        // Decide right away (planned or last known live time; the first check fetches live data).
        when (val step = ReminderPlan.next(nowLocal(), r.planned, r.estimate, false, r.leadMinutes)) {
            is ReminderPlan.Step.CheckAt -> alarms.schedule(r.key, step.at)
            else -> alarms.schedule(r.key, nowLocal())
        }
    }

    /** The user removes a reminder: also withdraw a notification that may already be showing. */
    fun remove(key: String) {
        forget(key)
        alarms.withdraw(key)
    }

    /** Done (notified or departed): drop it but leave its notification on screen. */
    private fun forget(key: String) {
        save(load().filter { it.key != key })
        alarms.cancel(key)
    }

    /**
     * Drops reminders whose departure (planned, or the last live estimate if later) is more than [graceMinutes]
     * in the past. Anything newer is kept so a reminder that fell due during a reboot is still checked.
     */
    fun prunePast(now: LocalDateTime = nowLocal(), graceMinutes: Long = GRACE_MINUTES) {
        val cutoff = now.minusMinutes(graceMinutes)
        val (keep, drop) = load().partition { maxOf(it.planned, it.estimate ?: it.planned) >= cutoff }
        if (drop.isEmpty()) return
        save(keep)
        drop.forEach { alarms.cancel(it.key) }
    }

    /** After a reboot alarms are gone: plan them again (past ones are checked immediately). */
    fun rescheduleAll() {
        prunePast()
        dueAlarms().forEach { (r, at) -> alarms.schedule(r.key, at) }
    }

    /**
     * At app start: a force-stop drops Android's alarms without a boot event, so plan again only those the
     * platform no longer holds (the others may be later check alarms that must not be pulled forward).
     */
    fun restoreMissing() {
        // No pruning: init already pruned with the long grace, and a late check alarm may be running check() right now.
        dueAlarms().forEach { (r, at) -> if (!alarms.isScheduled(r.key)) alarms.schedule(r.key, at) }
    }

    /** Every stored reminder with when its next check is due (past ones: now). Does not prune. */
    private fun dueAlarms(): List<Pair<Reminder, LocalDateTime>> {
        val now = nowLocal()
        return load().map { r -> r to maxOf(now, r.planned.minusMinutes(r.leadMinutes + 10L)) }
    }

    /** Called by the alarm. */
    suspend fun check(key: String) {
        val asked = find(key) ?: return
        val live = liveTime(asked)
        // The user may have removed it while we waited for the network.
        val r = find(key) ?: return
        // No live answer this time: trust the last one rather than the timetable (a 20-minute delay must not
        // turn into "already departed").
        val estimate = live?.at ?: r.estimate
        // A get-off alarm still matters on a cancelled trip's remaining part (the rider is on board): no "cancelled".
        val cancelled = live?.cancelled == true && r.kind == ReminderKind.DEPARTURE
        val step = ReminderPlan.next(nowLocal(), r.planned, estimate, cancelled, r.leadMinutes)
        Log.i("reminder", "${r.kind} ${r.line} ${r.planned.toLocalTime()}: live=${live != null} estimate=$estimate → $step")
        when (step) {
            is ReminderPlan.Step.Notify -> {
                alarms.notify(r, step.departure, cancelled = false)
                forget(r.key)
            }
            ReminderPlan.Step.Cancelled -> {
                alarms.notify(r, r.planned, cancelled = true)
                forget(r.key)
            }
            ReminderPlan.Step.Gone -> forget(r.key)
            is ReminderPlan.Step.CheckAt -> {
                val updated = r.copy(estimate = estimate)
                save(load().map { if (it.key == r.key) updated else it })
                alarms.schedule(updated.key, step.at)
            }
        }
    }

    /** The live time of [asked]'s departure (or arrival, for a get-off alarm); null without an answer in 9 s. */
    private suspend fun liveTime(asked: Reminder): LiveTime? = withTimeoutOrNull(9_000) {
        try {
            when (asked.kind) {
                ReminderKind.DEPARTURE -> repo.liveDepartures(asked.stationId, asked.planned.minusMinutes(1), limit = 30).items
                    .firstOrNull { it.line == asked.line && it.planned == asked.planned }
                    ?.let { LiveTime(it.estimated ?: it.planned, it.cancelled) }
                ReminderKind.ARRIVAL -> repo.liveArrival(asked)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("reminder", "no live data (${e.message})")
            null
        }
    }

    companion object {
        private const val KEY = "items"
        private const val GRACE_MINUTES = 10L
        private const val COLD_START_GRACE_MINUTES = 120L

        /** 0.2 kept the reminders as a string set (key "list"), which only Android can read; it hands them over here. */
        fun migrateLegacy(sp: Settings, legacy: Set<String>?) {
            if (legacy.isNullOrEmpty() || sp.hasKey(KEY)) return
            sp.putString(KEY, legacy.filter { Reminder.decode(it) != null }.joinToString("\n"))
        }
    }
}
