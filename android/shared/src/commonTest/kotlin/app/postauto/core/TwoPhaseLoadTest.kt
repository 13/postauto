package app.postauto.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlinx.io.IOException

class TwoPhaseLoadTest {
    private val shown = mutableListOf<String>()

    @Test fun timetableIsShownBeforeLiveArrives() = runTest {
        val liveGate = CompletableDeferred<String>()
        val job = async {
            loadTwoPhase(false, true, { "offline" }, { liveGate.await() }, { shown += it })
        }
        yield()
        assertEquals(listOf("offline"), shown) // on screen while live is still pending
        liveGate.complete("live")
        assertEquals(LoadOutcome.Live, job.await())
        assertEquals(listOf("offline", "live"), shown)
    }

    @Test fun liveFailsTimetableStays() = runTest {
        val r = loadTwoPhase(false, true, { "offline" }, { throw IOException("timeout") }, { shown += it })
        assertEquals(LoadOutcome.Offline, r)
        assertEquals(listOf("offline"), shown)
    }

    @Test fun offlineDeviceDoesNotTryLive() = runTest {
        var liveCalled = false
        val r = loadTwoPhase(false, false, { "offline" }, { liveCalled = true; "live" }, { shown += it })
        assertEquals(LoadOutcome.Offline, r)
        assertTrue(!liveCalled)
    }

    @Test fun liveOnScreenIsNotReplacedByTimetable() = runTest {
        var offlineCalled = false
        val r = loadTwoPhase(true, true, { offlineCalled = true; "offline" }, { throw IOException() }, { shown += it })
        assertEquals(LoadOutcome.StaleLive, r)
        assertTrue(!offlineCalled)
        assertTrue(shown.isEmpty())
    }

    @Test fun noTimetableButLiveWorks() = runTest {
        val r = loadTwoPhase(false, true, { throw IllegalStateException("no timetable") }, { "live" }, { shown += it })
        assertEquals(LoadOutcome.Live, r)
        assertEquals(listOf("live"), shown)
    }

    @Test fun nothingAvailableReportsTimetableError() = runTest {
        val err = IllegalStateException("no timetable")
        val r = loadTwoPhase<String>(false, true, { throw err }, { throw IOException() }, { shown += it })
        assertEquals(LoadOutcome.Failed(err), r)
    }

    @Test fun liveStartedIsSignalledOnlyWhenOnline() = runTest {
        var started = 0
        loadTwoPhase(false, false, { "o" }, { "l" }, {}, liveStarted = { started++ })
        loadTwoPhase(false, true, { "o" }, { "l" }, {}, liveStarted = { started++ })
        assertEquals(1, started)
    }

    @Test fun emptyLiveDoesNotHideTimetable() = runTest {
        val r = loadTwoPhase(false, true, { listOf("09:12 tomorrow") }, { emptyList() }, { shown += it.joinToString() }, isEmpty = { it.isEmpty() })
        assertEquals(LoadOutcome.Offline, r)
        assertEquals(listOf("09:12 tomorrow"), shown)
    }

    @Test fun emptyLiveIsShownWhenTimetableIsEmptyToo() = runTest {
        val r = loadTwoPhase(false, true, { emptyList<String>() }, { emptyList() }, { shown += "x" }, isEmpty = { it.isEmpty() })
        assertEquals(LoadOutcome.Live, r)
        assertEquals(listOf("x", "x"), shown)
    }

    @Test fun emptyLiveDoesNotBlankLiveOnScreen() = runTest {
        val r = loadTwoPhase(true, true, { listOf("06:00") }, { emptyList() }, { shown += it.joinToString() }, isEmpty = { it.isEmpty() })
        assertEquals(LoadOutcome.Offline, r)
        assertEquals(listOf("06:00"), shown)
    }

    @Test fun emptyLiveAndEmptyOfflinePublishesEmpty() = runTest {
        val r = loadTwoPhase(true, true, { emptyList<String>() }, { emptyList() }, { shown += it.joinToString() }, isEmpty = { it.isEmpty() })
        assertEquals(LoadOutcome.Live, r)
        assertEquals(listOf(""), shown)
    }
}
