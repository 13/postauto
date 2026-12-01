package app.postauto

import android.app.Application
import app.postauto.data.Prefs
import app.postauto.data.Reminders
import app.postauto.data.Repository
import app.postauto.data.TimetableStore
import app.postauto.data.UpdateWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class PostautoApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var repository: Repository
        private set
    lateinit var prefs: Prefs
        private set
    lateinit var reminders: Reminders
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        repository = Repository(this, TimetableStore(this))
        reminders = Reminders(this, repository)
        appScope.launch {
            repository.init()
            UpdateWorker.schedulePeriodic(this@PostautoApp, prefs.wifiOnly.value)
            // First launch: fetch the timetable as soon as Wi-Fi is available (user can force it on mobile data).
            if (!repository.store.hasTimetable) UpdateWorker.runNow(this@PostautoApp, anyNetwork = false, force = false)
        }
    }
}
