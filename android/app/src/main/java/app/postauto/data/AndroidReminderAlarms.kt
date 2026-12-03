package app.postauto.data


import app.postauto.core.*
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
import app.postauto.MainActivity
import app.postauto.PostautoApp
import app.postauto.R
import app.postauto.core.ZONE
import app.postauto.core.nowLocal
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant

/** AlarmManager wake-ups and notifications for [Reminders]. Exact alarms when allowed, otherwise the closest the system offers. */
class AndroidReminderAlarms(private val context: Context) : ReminderAlarms {
    override val available = true

    override fun canNotify(): Boolean = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    override fun cancel(key: String) = alarms().cancel(pending(key))

    override fun withdraw(key: String) = NotificationManagerCompat.from(context).cancel(key.hashCode())

    private fun alarms() = context.getSystemService(AlarmManager::class.java)

    private fun pending(key: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        key.hashCode(),
        Intent(context, ReminderReceiver::class.java).setAction(ACTION_CHECK).putExtra(EXTRA_KEY, key),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    override fun isScheduled(key: String): Boolean = PendingIntent.getBroadcast(
        context,
        key.hashCode(),
        Intent(context, ReminderReceiver::class.java).setAction(ACTION_CHECK).putExtra(EXTRA_KEY, key),
        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
    ) != null

    override fun schedule(key: String, at: LocalDateTime) {
        ensureChannel(context)
        val am = alarms()
        val ms = at.toInstant(ZONE).toEpochMilliseconds()
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        if (exact) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pending(key))
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pending(key))
        }
    }

    override suspend fun notify(r: Reminder, departure: LocalDateTime, cancelled: Boolean) {
        if (!canNotify()) return
        ensureChannel(context)
        val delay = between(r.planned, departure).inWholeMinutes
        val time = departure.hm() + if (delay > 0) " (+$delay)" else ""
        val text = if (cancelled) {
            context.getString(R.string.reminder_cancelled, r.planned.hm(), r.stationName)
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
            .setTimeoutAfter((r.leadMinutes + 10L) * 60_000)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(r.key.hashCode(), n)
        } catch (e: SecurityException) {
            Log.w(TAG, "notification not allowed", e)
        }
    }

    companion object {
        private const val TAG = "postauto"
        private const val CHANNEL = "reminders"

        /** Creates the reminder notification channel; idempotent (the system keeps an existing one). */
        fun ensureChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.reminder_channel), NotificationManager.IMPORTANCE_HIGH),
            )
        }
        const val ACTION_CHECK = "app.postauto.REMINDER_CHECK"
        const val EXTRA_KEY = "key"
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as PostautoApp
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> app.reminders.rescheduleAll()
            AndroidReminderAlarms.ACTION_CHECK -> {
                val key = intent.getStringExtra(AndroidReminderAlarms.EXTRA_KEY) ?: return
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
