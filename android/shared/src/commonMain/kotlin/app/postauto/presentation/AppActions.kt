package app.postauto.presentation

/** Things the screens trigger that only the host app can do. */
interface AppActions {
    /** Download the offline timetable now, on any network. */
    fun downloadTimetable()

    /** True where the timetable is refreshed in the background (Android); elsewhere the Wi-Fi switch is hidden. */
    val scheduledUpdates: Boolean get() = false

    fun wifiOnlyChanged(wifiOnly: Boolean)

    /** The disruption-alerts setting changed: start or stop the background check. */
    fun disruptionAlertsChanged(on: Boolean) = Unit

    /** Favourites or the last search changed (home-screen widgets follow them). */
    fun favoritesChanged()

    object None : AppActions {
        override fun downloadTimetable() = Unit
        override fun wifiOnlyChanged(wifiOnly: Boolean) = Unit
        override fun favoritesChanged() = Unit
    }
}
