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
 * ([liveOnScreen]); live data is only tried when [online]. Cancellation always propagates.
 */
suspend fun <T> loadTwoPhase(
    liveOnScreen: Boolean,
    online: Boolean,
    offline: suspend () -> T,
    live: suspend () -> T,
    publish: (T) -> Unit,
    liveStarted: () -> Unit = {},
): LoadOutcome {
    var offlineShown = false
    var offlineError: Throwable? = null
    if (!liveOnScreen) {
        try {
            publish(offline())
            offlineShown = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            offlineError = e
        }
    }
    if (online) {
        liveStarted()
        try {
            publish(live())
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
