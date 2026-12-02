package app.postauto.ui

import app.postauto.presentation.*
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.backhandler.BackHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** The whole app UI; every platform hosts this. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PostautoApp(vm: MainViewModel) {
    PostautoTheme {
        val screen by vm.screen.collectAsStateWithLifecycle()
        // Deprecated in favour of NavigationEventHandler, whose API is still settling; this one works on all targets.
        @Suppress("DEPRECATION")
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
