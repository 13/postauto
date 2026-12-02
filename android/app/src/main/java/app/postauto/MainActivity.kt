package app.postauto

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.postauto.core.Station
import app.postauto.data.Favorite
import app.postauto.data.UpdateWorker
import app.postauto.presentation.AppActions
import app.postauto.presentation.MainViewModel
import app.postauto.ui.PostautoApp
import app.postauto.widget.DeparturesWidget
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var pending: Favorite? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) pending = searchFrom(intent)
        val vm = viewModel()
        pending?.let { pending = null; vm.openFavorite(it) }
        setContent { PostautoApp(vm) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        searchFrom(intent)?.let { f ->
            viewModel().openFavorite(f)
        }
    }

    private fun viewModel(): MainViewModel {
        val app = application as PostautoApp
        val factory = viewModelFactory { initializer { MainViewModel(app.graph, AndroidActions(app)) } }
        return ViewModelProvider(this, factory)[MainViewModel::class.java]
    }

    /** A search handed over by the widget. */
    private fun searchFrom(i: Intent?): Favorite? {
        val fromId = i?.getStringExtra(EXTRA_FROM_ID) ?: return null
        val toId = i.getStringExtra(EXTRA_TO_ID)
        return Favorite(
            Station(fromId, i.getStringExtra(EXTRA_FROM_NAME).orEmpty()),
            toId?.let { Station(it, i.getStringExtra(EXTRA_TO_NAME).orEmpty()) },
        )
    }

    companion object {
        const val EXTRA_FROM_ID = "from_id"
        const val EXTRA_FROM_NAME = "from_name"
        const val EXTRA_TO_ID = "to_id"
        const val EXTRA_TO_NAME = "to_name"
    }
}

/** WorkManager scheduling and widget refreshes, triggered from the shared screens. */
private class AndroidActions(private val app: PostautoApp) : AppActions {
    override val scheduledUpdates = true

    override fun downloadTimetable() = UpdateWorker.runNow(app, anyNetwork = true)

    override fun wifiOnlyChanged(wifiOnly: Boolean) = UpdateWorker.schedulePeriodic(app, wifiOnly)

    override fun favoritesChanged() {
        app.appScope.launch { DeparturesWidget.refreshAutomatic(app) }
    }
}
