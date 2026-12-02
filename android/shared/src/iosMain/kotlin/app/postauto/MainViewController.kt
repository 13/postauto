package app.postauto

import androidx.compose.runtime.remember
import androidx.compose.ui.window.ComposeUIViewController
import app.postauto.core.log
import app.postauto.data.AppGraph
import app.postauto.data.IosPlatform
import app.postauto.data.IosReminderAlarms
import app.postauto.presentation.AppActions
import app.postauto.presentation.MainViewModel
import app.postauto.ui.PostautoApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import platform.UIKit.UIViewController

private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

private val graph: AppGraph by lazy {
    val alarms = IosReminderAlarms(scope)
    AppGraph(IosPlatform(), alarms).also { g ->
        alarms.lookup = g.reminders::find
        alarms.refreshAuthorization()
        scope.launch {
            g.repository.init()
            // No background scheduler here: fetch the timetable at start when it is missing or older than 6 days.
            IosActions.update(g, force = false)
        }
    }
}

private object IosActions : AppActions {
    override fun downloadTimetable() {
        scope.launch { update(graph, force = true) }
    }

    override fun wifiOnlyChanged(wifiOnly: Boolean) = Unit

    override fun favoritesChanged() = Unit

    suspend fun update(g: AppGraph, force: Boolean) {
        try {
            g.store.update(force)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("timetable update failed: $e")
        }
    }
}

/** Entry point for the Swift app: `MainViewControllerKt.MainViewController()`. */
@Suppress("FunctionName", "unused")
fun MainViewController(): UIViewController = ComposeUIViewController {
    val vm = remember { MainViewModel(graph, IosActions) }
    PostautoApp(vm)
}
