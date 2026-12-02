package app.postauto.ui

import app.postauto.presentation.*
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.activity.compose.BackHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** The whole app UI. */
@Composable
fun PostautoApp(vm: MainViewModel) {
    PostautoTheme {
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
