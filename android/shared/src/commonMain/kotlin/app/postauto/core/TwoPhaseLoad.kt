package app.postauto.core

import kotlinx.coroutines.CancellationException

/** How a two-phase load ended. */
sealed interface LoadOutcome {
    /** Live data is on screen. */
    data object Live : LoadOutcome
    /** Live data was not available; the timetable is on screen. */
    data object Offline : LoadOutcome
    /** Live data was on screen before and could not be refreshed: keep it, marked as not current. */
    data object StaleLive : LoadOutcome
    /** Nothing to show; [offlineError] says why the timetable failed (null if it was not tried). */
    data class Failed(val offlineError: Throwable?) : LoadOutcome
}

/**
 * Timetable first (instant), then live data. The timetable never replaces live data already on screen
 * ([liveOnScreen]) while live data is available; live data is only tried when [online]. An empty live answer does not
 * replace a non-empty timetable, even when live data is on screen (the timetable is then read and shown): EFA only looks a few hours ahead, the timetable also knows tomorrow morning's first bus.
 * Cancellation always propagates.
 */
suspend fun <T> loadTwoPhase(
    liveOnScreen: Boolean,
    online: Boolean,
    offline: suspend () -> T,
    live: suspend () -> T,
    publish: (T) -> Unit,
    liveStarted: () -> Unit = {},
    isEmpty: (T) -> Boolean = { false },
): LoadOutcome {
    var offlineShown = false
    var offlineHasItems = false
    var offlineError: Throwable? = null
    if (!liveOnScreen) {
        try {
            val o = offline()
            publish(o)
            offlineShown = true
            offlineHasItems = !isEmpty(o)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            offlineError = e
        }
    }
    if (online) {
        liveStarted()
        try {
            val l = live()
            if (isEmpty(l) && offlineHasItems) return LoadOutcome.Offline
            if (isEmpty(l) && liveOnScreen) {
                // Live data was on screen and now comes back empty: the timetable (tomorrow's first bus) beats a blank board.
                val o = try {
                    offline()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (o != null && !isEmpty(o)) {
                    publish(o)
                    return LoadOutcome.Offline
                }
            }
            publish(l)
            return LoadOutcome.Live
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // keep what is on screen
        }
    }
    return when {
        liveOnScreen -> LoadOutcome.StaleLive
        offlineShown -> LoadOutcome.Offline
        else -> LoadOutcome.Failed(offlineError)
    }
}
