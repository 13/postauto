package app.postauto.data

import app.postauto.core.sharedHttpClient
import io.ktor.client.HttpClient

import com.russhwolf.settings.Settings
import kotlinx.datetime.LocalDateTime
import okio.BufferedSource
import okio.Path

/** What the shared code needs from the operating system. One implementation per app (Android, desktop, iOS). */
interface Platform {
    /** Holds the offline timetable database. */
    val dataDir: Path
    val cacheDir: Path

    /** Small persistent key/value stores ("postauto", "timetable_store", "reminders"). */
    fun settings(name: String): Settings

    /** Current UI language code ("de", "it", "en" …); may change while the app runs. */
    fun language(): String

    fun isOnline(): Boolean

    /** The bundled stations.tsv (station, name_de, name_it, locality_de). */
    fun bundledStations(): BufferedSource
}

/** Alarms and notifications for departure reminders. */
interface ReminderAlarms {
    /** False where reminders are not offered (the UI hides the button). */
    val available: Boolean

    fun schedule(key: String, at: LocalDateTime)

    /** Whether the platform still holds an alarm for [key] (a force-stop silently drops Android's). */
    fun isScheduled(key: String): Boolean

    fun cancel(key: String)

    /** Show the reminder; [cancelled] = the trip was cancelled. */
    suspend fun notify(r: Reminder, departure: LocalDateTime, cancelled: Boolean)

    /** Withdraw a notification that is still showing. */
    fun withdraw(key: String)

    fun canNotify(): Boolean

    object None : ReminderAlarms {
        override val available = false
        override fun schedule(key: String, at: LocalDateTime) = Unit
        override fun isScheduled(key: String) = true
        override fun cancel(key: String) = Unit
        override suspend fun notify(r: Reminder, departure: LocalDateTime, cancelled: Boolean) = Unit
        override fun withdraw(key: String) = Unit
        override fun canNotify() = false
    }
}

/** The shared singletons of a running app. */
class AppGraph(val platform: Platform, alarms: ReminderAlarms, http: HttpClient = sharedHttpClient) {
    val prefs = Prefs(platform.settings("postauto"))
    val store = TimetableStore(platform.dataDir, platform.cacheDir, platform.settings("timetable_store"), http = http)
    val repository = Repository(platform, store, http, nameLanguage = { prefs.stopNameLanguage(platform.language()) })
    val reminders = Reminders(platform.settings("reminders"), repository, alarms)
    val disruptions = DisruptionWatch(prefs, repository)
}
