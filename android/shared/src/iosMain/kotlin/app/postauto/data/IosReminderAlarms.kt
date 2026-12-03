package app.postauto.data

import app.postauto.core.hm
import app.postauto.core.secondsUntil
import app.postauto.core.minusMinutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlinx.datetime.LocalDateTime
import app.postauto.presentation.reminderBody
import platform.Foundation.NSBundle
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNTimeIntervalNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter
import kotlin.concurrent.Volatile

/**
 * iOS cannot wake the app at a chosen time to check live data, so each reminder becomes one local notification at
 * the planned departure minus the lead time. Delays are therefore not followed (Android does follow them).
 */
class IosReminderAlarms(private val scope: CoroutineScope) : ReminderAlarms {
    /** Set once the reminder list exists (it is created after the alarms). */
    var lookup: (String) -> Reminder? = { null }

    private val center get() = UNUserNotificationCenter.currentNotificationCenter()

    @Volatile
    private var authorized = false

    override val available = true

    fun refreshAuthorization() {
        center.getNotificationSettingsWithCompletionHandler { s ->
            authorized = s?.authorizationStatus == UNAuthorizationStatusAuthorized || s?.authorizationStatus == UNAuthorizationStatusProvisional
        }
    }

    override fun schedule(key: String, at: LocalDateTime) {
        val r = lookup(key) ?: return
        post(r, r.planned.minusMinutes(r.leadMinutes.toLong()), r.planned, cancelled = false)
    }

    /** Pending local notifications survive the app being killed. */
    override fun isScheduled(key: String) = true

    override fun cancel(key: String) = center.removePendingNotificationRequestsWithIdentifiers(listOf(key))

    override suspend fun notify(r: Reminder, departure: LocalDateTime, cancelled: Boolean) = post(r, null, departure, cancelled)

    override fun withdraw(key: String) {
        cancel(key)
        center.removeDeliveredNotificationsWithIdentifiers(listOf(key))
    }

    override fun canNotify(): Boolean = authorized

    private fun post(r: Reminder, at: LocalDateTime?, departure: LocalDateTime, cancelled: Boolean) {
        scope.launch {
            // Texts come from the app's String Catalog (generated from shared/strings).
            val key = if (cancelled) "reminder_cancelled" else "reminder_text"
            val text = reminderBody(NSBundle.mainBundle.localizedStringForKey(key, null, null), departure, r.stationName)
            val content = UNMutableNotificationContent().apply {
                setTitle("${r.line} → ${r.destination}")
                setBody(text)
                setSound(UNNotificationSound.defaultSound)
            }
            // Same identifier = replaces an earlier request for this trip.
            val seconds = at?.let { secondsUntil(Clock.System.now(), it) } ?: 0L
            val trigger = UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(maxOf(1L, seconds).toDouble(), repeats = false)
            center.addNotificationRequest(UNNotificationRequest.requestWithIdentifier(r.key, content, trigger), withCompletionHandler = null)
        }
    }
}
