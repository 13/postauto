package app.postauto.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable

data class LatLon(val lat: Double, val lon: Double)

/** One-shot position for "stops near me". */
interface Locator {
    fun hasPermission(): Boolean

    suspend fun current(): LatLon?
}

/** The platform's locator, or null where "stops near me" is not offered. */
@Composable
expect fun rememberLocator(): Locator?

/** An action that asks for location permission if needed, then reports whether it was granted. */
@Composable
expect fun rememberLocationPermission(onResult: (Boolean) -> Unit): () -> Unit

/** An action that asks for permission to post notifications, or null when no permission is needed. */
@Composable
expect fun rememberNotificationPermission(onResult: (Boolean) -> Unit): (() -> Unit)?

/** The system's colour scheme (Android 12+ wallpaper colours), or null to use postauto's own. */
@Composable
expect fun platformColorScheme(dark: Boolean): ColorScheme?

/** Things the screens trigger that only the host app can do. */
interface AppActions {
    /** Download the offline timetable now, on any network. */
    fun downloadTimetable()

    /** True where the timetable is refreshed in the background (Android); elsewhere the Wi-Fi switch is hidden. */
    val scheduledUpdates: Boolean get() = false

    fun wifiOnlyChanged(wifiOnly: Boolean)

    /** Favourites or the last search changed (home-screen widgets follow them). */
    fun favoritesChanged()

    object None : AppActions {
        override fun downloadTimetable() = Unit
        override fun wifiOnlyChanged(wifiOnly: Boolean) = Unit
        override fun favoritesChanged() = Unit
    }
}
