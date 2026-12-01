package app.postauto.core

import app.postauto.core.ReminderPlan.Step
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlinx.datetime.LocalDateTime

class ReminderPlanTest {
    private fun t(h: Int, m: Int) = LocalDateTime(2026, 12, 1, h, m)

    @Test fun farAwayChecksTenMinutesBeforeTheReminder() {
        assertEquals(Step.CheckAt(t(16, 2)), ReminderPlan.next(t(15, 0), t(16, 17), null, false, 5))
    }

    @Test fun closeWakesAtReminderTime() {
        assertEquals(Step.CheckAt(t(16, 12)), ReminderPlan.next(t(16, 2), t(16, 17), null, false, 5))
    }

    @Test fun followsDelay() {
        // planned 16:17, live 16:21 → remind at 16:16
        assertEquals(Step.CheckAt(t(16, 16)), ReminderPlan.next(t(16, 12), t(16, 17), t(16, 21), false, 5))
        assertEquals(Step.Notify(t(16, 21)), ReminderPlan.next(t(16, 16), t(16, 17), t(16, 21), false, 5))
    }

    @Test fun notifiesAtReminderTime() {
        assertEquals(Step.Notify(t(16, 17)), ReminderPlan.next(t(16, 12), t(16, 17), null, false, 5))
    }

    @Test fun lateWakeStillNotifiesUntilDeparture() {
        assertEquals(Step.Notify(t(16, 17)), ReminderPlan.next(t(16, 16), t(16, 17), null, false, 5))
    }

    @Test fun goneAfterDeparture() {
        assertEquals(Step.Gone, ReminderPlan.next(t(16, 20), t(16, 17), null, false, 5))
    }

    @Test fun cancellation() {
        assertEquals(Step.Cancelled, ReminderPlan.next(t(16, 2), t(16, 17), null, true, 5))
    }

    @Test fun delayedPastPlannedTimeIsNotGone() {
        // planned 17:48, last known live 18:10: at 17:55 this is still a reminder for 18:05
        assertEquals(Step.CheckAt(t(18, 5)), ReminderPlan.next(t(17, 55), t(17, 48), t(18, 10), false, 5))
    }
}
