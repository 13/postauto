package app.postauto.core

import kotlinx.datetime.LocalDateTime
import kotlin.time.Duration.Companion.minutes

/**
 * When to remind about a departure. A reminder re-checks the live time a while before, then once more at the
 * reminder time, so the notification follows delays.
 */
object ReminderPlan {
    sealed interface Step {
        /** Post the notification now. */
        data class Notify(val departure: LocalDateTime) : Step
        /** Check again at [at]. */
        data class CheckAt(val at: LocalDateTime) : Step
        /** The departure is cancelled: tell the user now. */
        data object Cancelled : Step
        /** Too late (already departed): drop silently. */
        data object Gone : Step
    }

    /** [estimate] is the live departure time if known; [cancelled] if live data says so. */
    fun next(now: LocalDateTime, planned: LocalDateTime, estimate: LocalDateTime?, cancelled: Boolean, leadMinutes: Int): Step {
        if (cancelled) return Step.Cancelled
        val dep = estimate ?: planned
        if (dep < now.minusMinutes(1)) return Step.Gone
        val remindAt = dep.minusMinutes(leadMinutes.toLong())
        if (!now.isBefore(remindAt.minusSeconds(60))) return Step.Notify(dep)
        // Far away: look again 10 minutes before, when live data is meaningful; close: wake at the reminder time.
        return if (between(now, remindAt) > 12.minutes) {
            Step.CheckAt(remindAt.minusMinutes(10))
        } else {
            Step.CheckAt(remindAt)
        }
    }
}
