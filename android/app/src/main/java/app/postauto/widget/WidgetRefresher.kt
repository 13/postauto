package app.postauto.widget

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Loads fresh data for widgets, one refresh at a time. Kept free of Android types ([I] is the Glance id) so it
 * can be tested on the JVM.
 *
 * Every tap on a line chip starts a refresh. Run side by side, an older one that finishes last would store rows
 * for a filter the widget no longer shows, and the widget would stay blank. So refreshes take turns, and each
 * resolves the target only once it has its turn (the newest filter). A request that was overtaken by a newer one
 * that is still waiting for the same widget is dropped instead of queued: the newer one loads the same current target anyway, so
 * tapping chips quickly never builds up a backlog of 20 s loads. A running load that turns out stale is still
 * discarded when it ends, see [WidgetState.setResult].
 */
internal class WidgetRefresher<I : Any>(
    private val state: suspend (I) -> Preferences,
    private val resolve: (Preferences) -> WidgetTarget?,
    private val load: suspend (WidgetTarget) -> WidgetData?,
    private val edit: suspend (I, (MutablePreferences) -> Unit) -> Unit,
    private val done: suspend () -> Unit,
    /** The spinners are on: schedules the redraw that takes them away should this load never store a result. */
    private val loadingShown: suspend () -> Unit,
) {
    private val mutex = Mutex()
    private val lock = Any()
    private var counter = 0L

    /** Tickets of the requests that are queued or running, per widget; a request removes its own when it ends, however it ends. */
    private val live = HashMap<I, MutableSet<Long>>()

    suspend fun refresh(ids: Collection<I>) {
        if (ids.isEmpty()) return
        val ticket = synchronized(lock) { ++counter; ids.forEach { live.getOrPut(it) { HashSet() }.add(counter) }; counter }
        try {
            mutex.withLock {
                // Dropped only in favour of a newer request that is still alive; one that was cancelled has left [live].
                val mine = ids.filter { id -> synchronized(lock) { live[id].orEmpty().none { it > ticket } } }
                if (mine.isNotEmpty()) run(mine)
            }
        } finally {
            synchronized(lock) {
                ids.forEach { id -> live[id]?.let { it.remove(ticket); if (it.isEmpty()) live.remove(id) } }
            }
        }
        done()
    }

    private suspend fun run(ids: List<I>) {
        val targets = ids.associateWith { resolve(state(it)) }
        ids.forEach { id -> if (targets[id] != null) edit(id, WidgetState::setLoading) }
        loadingShown()
        val loaded = coroutineScope {
            targets.values.filterNotNull().distinctBy { it.dataKey }
                .map { t -> async { t.dataKey to load(t) } }
                .awaitAll().toMap()
        }
        ids.forEach { id ->
            val t = targets[id] ?: return@forEach
            edit(id) { WidgetState.setResult(it, loaded[t.dataKey], resolve(it)) }
        }
    }
}
