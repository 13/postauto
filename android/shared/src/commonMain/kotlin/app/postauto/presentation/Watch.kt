package app.postauto.presentation

import app.postauto.core.Station
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

// Bridge for UIs that cannot collect flows or call suspend functions themselves (Swift).

fun interface Cancellable {
    fun cancel()
}

/** Calls [onEach] with the current value and every change, on the main thread, until cancelled. */
fun <T> StateFlow<T>.watch(onEach: (T) -> Unit): Cancellable = watch(Dispatchers.Main, onEach)

fun <T> StateFlow<T>.watch(context: CoroutineContext, onEach: (T) -> Unit): Cancellable {
    val scope = CoroutineScope(SupervisorJob() + context)
    scope.launch { collect { onEach(it) } }
    return Cancellable { scope.cancel() }
}

/** Stop search with the result delivered on the main thread; cancel to drop a superseded query. */
fun MainViewModel.searchAsync(q: String, onResult: (List<Station>) -> Unit): Cancellable {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    scope.launch { onResult(search(q)) }
    return Cancellable { scope.cancel() }
}

/** Address and POI search (EFA) with the result on the main thread; cancel to drop a superseded query. */
fun MainViewModel.searchPlacesAsync(q: String, onResult: (List<Station>) -> Unit): Cancellable {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    scope.launch { onResult(searchPlaces(q)) }
    return Cancellable { scope.cancel() }
}
