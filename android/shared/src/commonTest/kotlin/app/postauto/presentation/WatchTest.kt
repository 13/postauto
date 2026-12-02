package app.postauto.presentation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class WatchTest {
    @Test fun watchEmitsCurrentThenUpdates() = runTest {
        val flow = MutableStateFlow(1)
        val seen = mutableListOf<Int>()
        val w = flow.watch(UnconfinedTestDispatcher(testScheduler)) { seen += it }
        flow.value = 2
        assertEquals(listOf(1, 2), seen)
        w.cancel()
    }

    @Test fun cancelledWatchStopsReceiving() = runTest {
        val flow = MutableStateFlow(1)
        val seen = mutableListOf<Int>()
        val w = flow.watch(UnconfinedTestDispatcher(testScheduler)) { seen += it }
        w.cancel()
        flow.value = 3
        assertEquals(listOf(1), seen)
    }
}
