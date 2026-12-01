package app.postauto.data

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import app.postauto.MainActivity
import app.postauto.PostautoApp
import app.postauto.R
import app.postauto.core.Mode
import app.postauto.core.ReminderPlan
import app.postauto.core.ZONE
import app.postauto.core.nowLocal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** "Remind me before this departure." */
data class Reminder(
    val stationId: String,
    val stationName: String,
    val line: String,
    val mode: Mode,
    val destination: String,
    val planned: LocalDateTime,
    val leadMinutes: Int = LEAD_MINUTES,
    /** Last live departure time seen; used when a later check cannot reach live data. */
    val estimate: LocalDateTime? = null,
) {
    val key: String get() = "$stationId|$line|$planned"

    fun encode() = listOf(stationId, stationName, line, mode.name, destination, planned.toString(), leadMinutes.toString(), estimate?.toString().orEmpty())
        .joinToString("\t") { it.replace('\t', ' ') }

    companion object {
        const val LEAD_MINUTES = 5

        fun decode(s: String): Reminder? = runCatching {
            val p = s.split('\t')
            Reminder(
                p[0], p[1], p[2], Mode.valueOf(p[3]), p[4], LocalDateTime.parse(p[5]), p[6].toInt(),
                p.getOrNull(7)?.takeIf { it.isNotBlank() }?.let(LocalDateTime::parse),
            )
        }.getOrNull()
    }
}

/**
 * Stores reminders and drives them with alarms: a check some minutes before (live delay), then the notification.
 * Exact alarms when allowed, otherwise the closest the system offers.
 */
class Reminders(private val context: Context, private val repo: Repository) {
    private val sp = context.getSharedPreferences("reminders", Context.MODE_PRIVATE)
    private val _active = MutableStateFlow(load().map { it.key }.toSet())
    val active: StateFlow<Set<String>> = _active.asStateFlow()

    private fun load(): List<Reminder> = sp.getStringSet(KEY, emptySet()).orEmpty().mapNotNull(Reminder::decode)

    private fun save(list: List<Reminder>) {
        sp.edit { putStringSet(KEY, list.map { it.encode() }.toSet()) }
        _active.value = list.map { it.key }.toSet()
    }

    fun canNotify(): Boolean = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun add(r: Reminder) {
        save(load().filter { it.key != r.key } + r)
        // Decide right away (uses the planned time; the first check fetches live data).
        when (val step = ReminderPlan.next(nowLocal(), r.planned, null, false, r.leadMinutes)) {
            is ReminderPlan.Step.CheckAt -> schedule(r, step.at)
            else -> schedule(r, nowLocal())
        }
    }

    /** The user removes a reminder: also withdraw a notification that may already be showing. */
    fun remove(key: String) {
        forget(key)
        NotificationManagerCompat.from(context).cancel(key.hashCode())
    }

    /** Done (notified or departed): drop it but leave its notification on screen. */
    private fun forget(key: String) {
        save(load().filter { it.key != key })
        alarms().cancel(pending(key))
    }

    /** After a reboot alarms are gone: plan them again (past ones are checked immediately). */
    fun rescheduleAll() {
        val now = nowLocal()
        load().forEach { r -> schedule(r, maxOf(now, r.planned.minusMinutes(r.leadMinutes + 10L))) }
    }

    /** Called by the alarm. */
    suspend fun check(key: String) {
        val r = load().firstOrNull { it.key == key } ?: return
        val live = withTimeoutOrNull(9_000) {
            try {
                repo.liveDepartures(r.stationId, r.planned.minusMinutes(1), limit = 30).items
                    .firstOrNull { it.line == r.line && it.planned == r.planned }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "reminder: no live data (${e.message})")
                null
            }
        }
        // No live answer this time: trust the last one rather than the timetable (a 20-minute delay must not
        // turn into "already departed").
        val estimate = live?.estimated ?: live?.planned ?: r.estimate
        val step = ReminderPlan.next(nowLocal(), r.planned, estimate, live?.cancelled == true, r.leadMinutes)
        Log.i(TAG, "reminder ${r.line} ${r.planned.toLocalTime()}: live=${live != null} estimate=$estimate → $step")
        when (step) {
            is ReminderPlan.Step.Notify -> {
                notify(r, step.departure, cancelled = false)
                forget(r.key)
            }
            ReminderPlan.Step.Cancelled -> {
                notify(r, r.planned, cancelled = true)
                forget(r.key)
            }
            ReminderPlan.Step.Gone -> forget(r.key)
            is ReminderPlan.Step.CheckAt -> {
                val updated = r.copy(estimate = estimate)
                save(load().map { if (it.key == r.key) updated else it })
                schedule(updated, step.at)
            }
        }
    }

    private fun alarms() = context.getSystemService(AlarmManager::class.java)

    private fun pending(key: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        key.hashCode(),
        Intent(context, ReminderReceiver::class.java).setAction(ACTION_CHECK).putExtra(EXTRA_KEY, key),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun schedule(r: Reminder, at: LocalDateTime) {
        val am = alarms()
        val ms = at.atZone(ZONE).toInstant().toEpochMilli()
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        if (exact) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pending(r.key))
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pending(r.key))
        }
    }

    private fun notify(r: Reminder, departure: LocalDateTime, cancelled: Boolean) {
        if (!canNotify()) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.reminder_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val delay = java.time.Duration.between(r.planned, departure).toMinutes()
        val time = departure.format(HM) + if (delay > 0) " (+$delay)" else ""
        val text = if (cancelled) {
            context.getString(R.string.reminder_cancelled, r.planned.format(HM), r.stationName)
        } else {
            context.getString(R.string.reminder_text, time, r.stationName)
        }
        val open = PendingIntent.getActivity(
            context,
            r.key.hashCode(),
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_FROM_ID, r.stationId)
                .putExtra(MainActivity.EXTRA_FROM_NAME, r.stationName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("${r.line} → ${r.destination}")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(java.time.Duration.ofMinutes(r.leadMinutes + 10L).toMillis())
            .build()
        try {
            NotificationManagerCompat.from(context).notify(r.key.hashCode(), n)
        } catch (e: SecurityException) {
            Log.w(TAG, "notification not allowed", e)
        }
    }

    companion object {
        private const val TAG = "postauto"
        private const val KEY = "list"
        private const val CHANNEL = "reminders"
        const val ACTION_CHECK = "app.postauto.REMINDER_CHECK"
        const val EXTRA_KEY = "key"
        private val HM = DateTimeFormatter.ofPattern("HH:mm")
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as PostautoApp
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> app.reminders.rescheduleAll()
            Reminders.ACTION_CHECK -> {
                val key = intent.getStringExtra(Reminders.EXTRA_KEY) ?: return
                val done = goAsync()
                app.appScope.launch {
                    try {
                        app.repository.awaitReady()
                        app.reminders.check(key)
                    } finally {
                        done.finish()
                    }
                }
            }
        }
    }
}
