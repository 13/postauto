package app.postauto.data

import app.postauto.core.hm
import app.postauto.core.secondsUntil
import app.postauto.core.minusMinutes
import kotlin.time.Clock
import kotlinx.datetime.LocalDateTime
import app.postauto.presentation.reminderBody
import platform.Foundation.NSBundle
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationInterruptionLevel
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNTimeIntervalNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter
import kotlin.concurrent.Volatile

/**
 * iOS cannot wake the app at a chosen time to check live data, so each reminder is one local notification at the
 * departure (or arrival, for a get-off alarm) minus the lead time, from the last live time known. A later delay moves
 * it only when the app learns of it: the board on screen, or a background refresh (iOS decides when; see
 * [Reminders.followLive]). Android checks live data shortly before each reminder.
 */
class IosReminderAlarms : ReminderAlarms {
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
        // The last live time known when it was set (get-off alarms carry the live arrival), else the timetable.
        val time = r.estimate ?: r.planned
        post(r, time.minusMinutes(r.leadMinutes.toLong()), time, cancelled = false)
    }

    /** Pending local notifications survive the app being killed. */
    override fun isScheduled(key: String) = true

    override fun cancel(key: String) = center.removePendingNotificationRequestsWithIdentifiers(listOf(key))

    /** Under its own identifier: the forget() that follows cancels the pending request for the key. */
    override suspend fun notify(r: Reminder, departure: LocalDateTime, cancelled: Boolean) = post(r, null, departure, cancelled)

    override fun withdraw(key: String) {
        cancel(key)
        center.removePendingNotificationRequestsWithIdentifiers(listOf(nowId(key)))
        center.removeDeliveredNotificationsWithIdentifiers(listOf(key, nowId(key)))
    }

    private fun nowId(key: String) = "$key|now"

    override fun canNotify(): Boolean = authorized

    /** Synchronous, so a post followed by a cancel/withdraw for the same key is applied in that order. */
    private fun post(r: Reminder, at: LocalDateTime?, departure: LocalDateTime, cancelled: Boolean) {
        // Texts come from the app's String Catalog (generated from shared/strings).
        val key = when {
            cancelled -> "reminder_cancelled"
            r.kind == ReminderKind.ARRIVAL -> "reminder_arrival_text"
            else -> "reminder_text"
        }
        val text = reminderBody(NSBundle.mainBundle.localizedStringForKey(key, null, null), departure, r.stationName)
        val content = UNMutableNotificationContent().apply {
            setTitle("${r.line} → ${r.destination}")
            setBody(text)
            setSound(UNNotificationSound.defaultSound)
            // Breaks through a Focus (the app has the Time Sensitive entitlement): the bus will not wait.
            setInterruptionLevel(UNNotificationInterruptionLevel.UNNotificationInterruptionLevelTimeSensitive)
            // Tapping it opens this stop's board (Swift: ForegroundNotifications, as Android's reminder intent).
            setUserInfo(mapOf<Any?, Any?>(NOTIFICATION_FROM to r.stationId))
        }
        // Same identifier = replaces an earlier request for this trip. One posted now ([notify]) has its own.
        val seconds = at?.let { secondsUntil(Clock.System.now(), it) } ?: 0L
        val trigger = UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(maxOf(1L, seconds).toDouble(), repeats = false)
        val id = if (at == null) nowId(r.key) else r.key
        center.addNotificationRequest(UNNotificationRequest.requestWithIdentifier(id, content, trigger), withCompletionHandler = null)
    }
}

/** userInfo keys of a notification that opens a board when tapped (read in Swift: PostautoApp.swift). */
const val NOTIFICATION_FROM = "from"
const val NOTIFICATION_TO = "to"
