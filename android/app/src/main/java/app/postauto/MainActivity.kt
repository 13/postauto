package app.postauto

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.postauto.core.Log
import app.postauto.core.Station
import app.postauto.data.UpdateFailure
import app.postauto.update.AndroidApkInstaller
import kotlinx.coroutines.flow.filterNotNull
import app.postauto.data.DisruptionWorker
import app.postauto.data.Favorite
import app.postauto.data.FavoriteShortcuts
import app.postauto.data.UpdateWorker
import app.postauto.presentation.AppActions
import app.postauto.presentation.MainViewModel
import app.postauto.ui.PostautoApp
import app.postauto.widget.DeparturesWidget
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val vm = viewModel()
        if (savedInstanceState == null) openSearchFrom(intent, vm)
        setContent { PostautoApp(vm, (application as PostautoApp).updater) }
        // The system's update confirmation, shown when the activity is in the foreground.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                AndroidApkInstaller.confirmation.filterNotNull().collect {
                    val confirm = AndroidApkInstaller.takeConfirmation() ?: return@collect
                    try {
                        startActivity(confirm)
                    } catch (e: ActivityNotFoundException) {
                        Log.e("update", "no installer activity: ${e.message}")
                        (application as PostautoApp).updater?.installResult(aborted = false, failure = UpdateFailure.INSTALL_FAILED, detail = "no installer")
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // App start or back in the foreground: a daily update check (only when online and enabled).
        (application as PostautoApp).updater?.autoCheckIfDue()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openSearchFrom(intent, viewModel())
    }

    private fun viewModel(): MainViewModel {
        val app = application as PostautoApp
        val factory = viewModelFactory { initializer { MainViewModel(app.graph, AndroidActions(app)) } }
        return ViewModelProvider(this, factory)[MainViewModel::class.java]
    }

    /**
     * A search handed over by the widget, a notification or a launcher shortcut. The intent is untrusted (the
     * activity is exported): the ids open a saved favourite (places included), else stations are resolved against
     * the index once it is ready; extra names are ignored.
     */
    private fun openSearchFrom(i: Intent?, vm: MainViewModel) {
        val fromId = i?.getStringExtra(EXTRA_FROM_ID) ?: return
        val toId = i.getStringExtra(EXTRA_TO_ID)
        if (i.getBooleanExtra(EXTRA_SHORTCUT, false)) {
            // Lets the launcher rank the shortcuts by use.
            (application as PostautoApp).prefs.favoriteByIds(fromId, toId)?.let { ShortcutManagerCompat.reportShortcutUsed(this, it.key) }
        }
        if (vm.openFavoriteByIds(fromId, toId)) return
        val repo = (application as PostautoApp).repository
        lifecycleScope.launch {
            repo.awaitReady()
            val from = stationFromExtras(fromId, repo::station) ?: return@launch
            vm.openFavorite(Favorite(from, stationFromExtras(toId, repo::station)))
        }
    }

    companion object {
        const val EXTRA_FROM_ID = "from_id"
        const val EXTRA_FROM_NAME = "from_name"
        const val EXTRA_TO_ID = "to_id"
        const val EXTRA_TO_NAME = "to_name"
        const val EXTRA_SHORTCUT = "shortcut"
    }
}

/** WorkManager scheduling and widget refreshes, triggered from the shared screens. */
private class AndroidActions(private val app: PostautoApp) : AppActions {
    override val scheduledUpdates = true

    override fun downloadTimetable() = UpdateWorker.runNow(app, anyNetwork = true)

    override fun wifiOnlyChanged(wifiOnly: Boolean) = UpdateWorker.schedulePeriodic(app, wifiOnly)

    override fun disruptionAlertsChanged(on: Boolean) = DisruptionWorker.sync(app, on)

    override fun favoritesChanged() {
        app.appScope.launch { DeparturesWidget.refreshAutomatic(app) }
        app.appScope.launch { FavoriteShortcuts.update(app, app.prefs.favorites.value) }
    }
}

/** The station for a launch extra: only one the index knows, under the index's name, never the extra's. */
internal fun stationFromExtras(id: String?, lookup: (String) -> Station?): Station? = id?.let(lookup)
