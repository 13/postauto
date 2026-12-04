package app.postauto.ui

import app.postauto.presentation.*
import app.postauto.data.Updater
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** The whole app UI. */
@Composable
fun PostautoApp(vm: MainViewModel, updater: Updater?) {
    val theme by vm.theme.collectAsStateWithLifecycle()
    val dynamicColor by vm.dynamicColor.collectAsStateWithLifecycle()
    PostautoTheme(theme, dynamicColor) {
        SystemBars(LocalDarkTheme.current)
        val screen by vm.screen.collectAsStateWithLifecycle()
        BackHandler(enabled = screen != Screen.Home) { vm.back() }
        AnimatedContent(screen, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "screen") { sc ->
            when (sc) {
                Screen.Home -> HomeScreen(vm, updater)
                is Screen.Picker -> StationPickerScreen(vm, sc.target)
                Screen.Settings -> SettingsScreen(vm)
                Screen.About -> AboutScreen(vm, updater)
            }
        }
    }
}

/** Status and navigation bar icons follow the app's theme, which may differ from the system's. */
@Composable
private fun SystemBars(dark: Boolean) {
    val activity = LocalActivity.current as? ComponentActivity ?: return
    LaunchedEffect(dark) {
        val transparent = android.graphics.Color.TRANSPARENT
        val style = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
        activity.enableEdgeToEdge(style, style)
    }
}
