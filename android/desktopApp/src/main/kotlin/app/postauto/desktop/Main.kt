package app.postauto.desktop

import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.postauto.core.log
import app.postauto.data.AppGraph
import app.postauto.data.DesktopPlatform
import app.postauto.data.ReminderAlarms
import app.postauto.ui.AppActions
import app.postauto.ui.MainViewModel
import app.postauto.ui.PostautoApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

fun main() {
    val graph = AppGraph(DesktopPlatform(), ReminderAlarms.None)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val actions = DesktopActions(graph, scope)
    scope.launch {
        graph.repository.init()
        // No background scheduler on desktop: fetch the timetable at start when it is missing or older than 6 days.
        actions.update(force = false)
    }
    application {
        val vm = remember { MainViewModel(graph, actions) }
        Window(
            onCloseRequest = ::exitApplication,
            title = "postauto",
            state = rememberWindowState(size = DpSize(420.dp, 860.dp)),
        ) {
            PostautoApp(vm)
        }
    }
}

/** Timetable downloads run in the app scope; Wi-Fi-only and widgets have no meaning on desktop. */
private class DesktopActions(private val graph: AppGraph, private val scope: CoroutineScope) : AppActions {
    override fun downloadTimetable() {
        scope.launch { update(force = true) }
    }

    override fun wifiOnlyChanged(wifiOnly: Boolean) = Unit

    override fun favoritesChanged() = Unit

    suspend fun update(force: Boolean) {
        try {
            graph.store.update(force)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Shown in Settings via store.lastError; the old timetable stays in use.
            log("timetable update failed: $e")
        }
    }
}
