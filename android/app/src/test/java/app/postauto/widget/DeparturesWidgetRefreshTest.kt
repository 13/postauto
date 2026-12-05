package app.postauto.widget

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import app.postauto.core.Source
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class DeparturesWidgetRefreshTest {
    private val a = WidgetTarget("s1", "Stop", null, null, setOf("201"))
    private val ab = a.copy(lines = setOf("201", "110"))
    private val b = a.copy(lines = setOf("110"))

    /** One widget whose chosen filter is [current]; the favourite's filter is what the user last tapped. */
    private class Fixture(var current: WidgetTarget, val gates: Map<String, CompletableDeferred<Unit>> = emptyMap()) {
        val prefs: MutablePreferences = mutablePreferencesOf()
        val loads = mutableListOf<String>()
        /** Whether the spinner was on when the refresher asked for its expiry redraw. */
        val loadingShownWhileLoading = mutableListOf<Boolean>()
        val refresher = WidgetRefresher<Int>(
            state = { prefs },
            resolve = { current },
            load = { t ->
                loads += t.dataKey
                gates[t.dataKey]?.await()
                WidgetData(t.dataKey, emptyList(), Source.LIVE, LocalDateTime(2026, 12, 5, 10, 0))
            },
            edit = { _, block -> block(prefs) },
            done = {},
            loadingShown = { loadingShownWhileLoading += WidgetState.loading(prefs) },
        )
    }

    @Test
    fun aLoadAsksForTheSpinnerExpiryRedrawBeforeItRuns() = runBlocking {
        // A load that dies with its process stores no result; only the redraw set up front takes its spinner away.
        val gate = CompletableDeferred<Unit>()
        val f = Fixture(a, mapOf(a.dataKey to gate))
        val job = async { f.refresher.refresh(listOf(1)) }
        while (f.loads.isEmpty()) kotlinx.coroutines.yield()
        assertEquals(listOf(true), f.loadingShownWhileLoading)
        gate.complete(Unit)
        job.await()
    }

    @Test
    fun staleRefreshDoesNotOverwriteNewerFilter() = runBlocking {
        val gateA = CompletableDeferred<Unit>()
        val f = Fixture(a, mapOf(a.dataKey to gateA))
        val first = async { f.refresher.refresh(listOf(1)) } // slow load for filter A
        while (f.loads.isEmpty()) kotlinx.coroutines.yield()
        f.current = ab // the user taps another chip
        val second = async { f.refresher.refresh(listOf(1)) } // queued behind A's slow load
        kotlinx.coroutines.yield()
        gateA.complete(Unit)
        first.await(); second.await()
        val data = WidgetState.data(f.prefs, f.current)
        assertNotNull(data, "widget must not stay blank")
        assertEquals(ab.dataKey, data.targetKey)
        assertEquals(false, WidgetState.loading(f.prefs))
    }

    @Test
    fun rapidChipTapsEndOnLastSelection() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val f = Fixture(a, mapOf(a.dataKey to gate, b.dataKey to gate))
        val jobs = mutableListOf<kotlinx.coroutines.Deferred<Unit>>()
        jobs += async { f.refresher.refresh(listOf(1)) } // A
        while (f.loads.isEmpty()) kotlinx.coroutines.yield()
        f.current = b
        jobs += async { f.refresher.refresh(listOf(1)) } // B
        kotlinx.coroutines.yield()
        f.current = a
        jobs += async { f.refresher.refresh(listOf(1)) } // A again
        kotlinx.coroutines.yield()
        gate.complete(Unit)
        jobs.forEach { it.await() }
        assertEquals(a.dataKey, WidgetState.data(f.prefs, f.current)?.targetKey)
        assertEquals(false, WidgetState.loading(f.prefs))
        // No backlog: the superseded middle tap (B) is never loaded.
        assertEquals(listOf(a.dataKey, a.dataKey), f.loads)
    }

    @Test
    fun cancelledNewerRequestDoesNotDropOlderOne() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val f = Fixture(a, mapOf(a.dataKey to gate))
        val first = async { f.refresher.refresh(listOf(1)) } // A, running
        while (f.loads.isEmpty()) kotlinx.coroutines.yield()
        f.current = b
        val second = async { f.refresher.refresh(listOf(1)) } // B, queued
        kotlinx.coroutines.yield()
        f.current = ab
        val third = async { f.refresher.refresh(listOf(1)) } // C, queued, then cancelled
        kotlinx.coroutines.yield()
        third.cancel()
        f.current = b
        gate.complete(Unit)
        first.await(); second.await()
        assertEquals(listOf(a.dataKey, b.dataKey), f.loads)
        assertEquals(b.dataKey, WidgetState.data(f.prefs, f.current)?.targetKey)
    }

    @Test
    fun failingLoadDoesNotBlockNextRefresh() = runBlocking {
        var fail = true
        val prefs = mutablePreferencesOf()
        val r = WidgetRefresher<Int>(
            state = { prefs },
            resolve = { a },
            load = { t ->
                if (fail) error("boom")
                WidgetData(t.dataKey, emptyList(), Source.LIVE, LocalDateTime(2026, 12, 5, 10, 0))
            },
            edit = { _, block -> block(prefs) },
            done = {},
            loadingShown = {},
        )
        assertFailsWith<IllegalStateException> { r.refresh(listOf(1)) }
        fail = false
        r.refresh(listOf(1)) // lock released, no leftover ticket
        assertEquals(a.dataKey, WidgetState.data(prefs, a)?.targetKey)
    }

    @Test
    fun refreshOfOtherWidgetIsNotDropped() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val f = Fixture(a, mapOf(a.dataKey to gate))
        val running = async { f.refresher.refresh(listOf(0)) }
        while (f.loads.isEmpty()) kotlinx.coroutines.yield()
        val one = async { f.refresher.refresh(listOf(1)) } // queued, widget 1
        kotlinx.coroutines.yield()
        val two = async { f.refresher.refresh(listOf(2)) } // queued, widget 2: not a newer request for widget 1
        kotlinx.coroutines.yield()
        gate.complete(Unit)
        running.await(); one.await(); two.await()
        assertEquals(3, f.loads.size)
    }
}
