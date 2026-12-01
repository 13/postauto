package app.postauto.data

import app.postauto.core.Mode
import app.postauto.core.nowLocal
import app.postauto.core.plusMinutes
import app.postauto.core.truncatedToMinutes
import com.russhwolf.settings.MapSettings
import kotlinx.datetime.LocalDateTime
import okio.Buffer
import okio.BufferedSource
import okio.Path
import okio.Path.Companion.toPath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RemindersTest {
    private class FakeAlarms : ReminderAlarms {
        val scheduled = mutableMapOf<String, LocalDateTime>()
        val withdrawn = mutableListOf<String>()
        override val available = true
        override fun schedule(key: String, at: LocalDateTime) { scheduled[key] = at }
        override fun cancel(key: String) { scheduled.remove(key) }
        override fun notify(r: Reminder, departure: LocalDateTime, cancelled: Boolean) = Unit
        override fun withdraw(key: String) { withdrawn += key }
        override fun canNotify() = true
    }

    private val platform = object : Platform {
        override val dataDir: Path = "/nonexistent".toPath()
        override val cacheDir: Path = "/nonexistent".toPath()
        override fun settings(name: String) = MapSettings()
        override fun language() = "de"
        override fun isOnline() = false
        override fun bundledStations(): BufferedSource = Buffer().writeUtf8("station\tde\tit\tloc\n")
    }

    private val settings = MapSettings()
    private val alarms = FakeAlarms()
    private val repo = Repository(platform, TimetableStore(platform.dataDir, platform.cacheDir, MapSettings()))
    private fun reminders() = Reminders(settings, repo, alarms)

    private val dep = nowLocal().truncatedToMinutes().plusMinutes(60)
    private val r = Reminder("it:1:10", "Dorf Tirol, Busbahnhof", "221", Mode.BUS, "Meran", dep)

    @Test fun addSchedulesCheckTenMinutesBeforeReminderTime() {
        reminders().add(r)
        assertEquals(dep.plusMinutes(-15), alarms.scheduled[r.key])
    }

    @Test fun survivesRestartAndCanBeRemoved() {
        reminders().add(r)
        val again = reminders()
        assertEquals(setOf(r.key), again.active.value)
        again.remove(r.key)
        assertTrue(reminders().active.value.isEmpty())
        assertEquals(listOf(r.key), alarms.withdrawn)
    }

    @Test fun findReturnsStoredReminderByKey() {
        reminders().add(r)
        assertEquals(r, reminders().find(r.key))
        assertEquals(null, reminders().find("it:1:10|999|2020-01-01T00:00"))
    }

    @Test fun encodingRoundTrips() {
        val x = r.copy(estimate = dep.plusMinutes(7), destination = "Meran\tBahnhof")
        assertEquals(x.copy(destination = "Meran Bahnhof"), Reminder.decode(x.encode()))
    }
}
