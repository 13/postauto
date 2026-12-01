package app.postauto

import app.postauto.core.*
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.postauto.ui.HomeScreen
import app.postauto.ui.MainViewModel
import app.postauto.ui.PostautoTheme
import app.postauto.ui.Screen
import app.postauto.ui.SettingsScreen
import app.postauto.core.Station
import app.postauto.data.Favorite
import app.postauto.ui.StationPickerScreen

class MainActivity : ComponentActivity() {
    private var pending: Favorite? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) pending = searchFrom(intent)
        setContent {
            PostautoTheme {
                val vm: MainViewModel = viewModel()
                pending?.let { pending = null; vm.openFavorite(it) }
                val screen by vm.screen.collectAsStateWithLifecycle()
                BackHandler(enabled = screen != Screen.Home) { vm.back() }
                AnimatedContent(screen, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "screen") { sc ->
                    when (sc) {
                        Screen.Home -> HomeScreen(vm)
                        is Screen.Picker -> StationPickerScreen(vm, sc.target)
                        Screen.Settings -> SettingsScreen(vm)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        searchFrom(intent)?.let { f ->
            androidx.lifecycle.ViewModelProvider(this)[MainViewModel::class.java].openFavorite(f)
        }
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
