package app.postauto.data

import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A widget on a slow link waits out the live step and then the offline fallback's trip-updates download; a budget
 * shorter than both together showed "failed" instead of the offline board. Uses the real deadlines, so raising one of
 * them breaks this test rather than the widget.
 */
class WidgetLoadTimeoutTest {
    @Test
    fun widgetBudgetCoversLiveStepAndTripUpdatesWithMargin() {
        val worstCase = Repository.LIVE_DEADLINE_MS + Repository.TRIP_UPDATES_DEADLINE_MS
        assertTrue(WIDGET_LOAD_TIMEOUT_MS >= worstCase + MARGIN_MS, "budget $WIDGET_LOAD_TIMEOUT_MS ms < $worstCase ms + margin")
    }

    private companion object {
        /** Room for the timetable query, the name lookup and a busy device. */
        const val MARGIN_MS = 5_000L
    }
}
