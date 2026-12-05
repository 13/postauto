package app.postauto.data

import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSBundle
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNUserNotificationCenter
import kotlin.coroutines.resume

/** Asked each time: a background launch must not rely on a cached answer from an earlier start. */
internal suspend fun notificationsAllowed(): Boolean = suspendCancellableCoroutine { cont ->
    UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { s ->
        val st = s?.authorizationStatus
        cont.resume(st == UNAuthorizationStatusAuthorized || st == UNAuthorizationStatusProvisional)
    }
}

/** One notification for a new service alert, shown now; the alert id keeps a repeat from stacking. */
internal fun postDisruption(hit: DisruptionHit, lang: String) {
    val a = hit.alert
    val f = hit.favorite
    val content = UNMutableNotificationContent().apply {
        setTitle(a.title(lang).ifBlank { NSBundle.mainBundle.localizedStringForKey("disruption_title", null, null) })
        setSubtitle(f.from.name + (f.to?.let { " → " + it.name } ?: ""))
        setBody(a.text(lang))
        setSound(UNNotificationSound.defaultSound)
        // Tapping it opens the favourite's board, as on Android.
        setUserInfo(listOfNotNull(NOTIFICATION_FROM to f.from.id, f.to?.let { NOTIFICATION_TO to it.id }).toMap<Any?, Any?>())
    }
    // No trigger: delivered right away.
    UNUserNotificationCenter.currentNotificationCenter().addNotificationRequest(
        UNNotificationRequest.requestWithIdentifier("alert:" + a.id, content, null),
        withCompletionHandler = null,
    )
}
