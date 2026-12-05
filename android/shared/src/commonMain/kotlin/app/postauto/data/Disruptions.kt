package app.postauto.data

import app.postauto.core.Alert
import app.postauto.core.Log
import app.postauto.core.minusDays
import app.postauto.core.nowLocal
import app.postauto.core.stationOf
import app.postauto.presentation.lineOfKey
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDateTime
import kotlin.time.Duration.Companion.minutes

/** A service alert to notify, with the (first) favourite it touches: tapping the notification opens that one. */
data class DisruptionHit(val alert: Alert, val favorite: Favorite)

/**
 * The alerts to notify now: active at [now], not in [notified], and touching a favourite. An alert touches a favourite
 * when it names a stop point of its start or destination station, or a route whose line is in the favourite's line
 * filter (route lines from [routeLines], GTFS-RT route id → line name). A favourite without a filter matches by
 * station only: which lines serve it is not known here, and every line of the network would be too many.
 * Places (addresses, POIs) have no stop id and match nothing. One hit per alert, in the alerts' order.
 */
fun disruptionsToNotify(
    alerts: List<Alert>,
    favorites: List<Favorite>,
    notified: Set<String>,
    now: LocalDateTime,
    routeLines: Map<String, String>,
): List<DisruptionHit> {
    if (favorites.isEmpty()) return emptyList()
    return alerts.mapNotNull { a ->
        if (a.id in notified || !a.activeAt(now)) return@mapNotNull null
        favorites.firstOrNull { touches(a, it, routeLines) }?.let { DisruptionHit(a, it) }
    }.distinctBy { it.alert.id }
}

/** Mirrors [touches]: a favourite matches through a stop (not a place) at either end, or through a line filter. */
private fun canMatchAlert(f: Favorite): Boolean =
    f.lines.isNotEmpty() || listOfNotNull(f.from, f.to).any { !it.isPlace }

private fun touches(a: Alert, f: Favorite, routeLines: Map<String, String>): Boolean {
    val stations = listOfNotNull(f.from, f.to).filterNot { it.isPlace }.map { it.id }.toSet()
    if (stations.isNotEmpty() && a.stopIds.any { stationOf(it) in stations }) return true
    if (f.lines.isEmpty()) return false
    val lines = f.lines.map(::lineOfKey).toSet()
    return a.routeIds.any { routeLines[it] in lines }
}

/**
 * The notified ids worth keeping: those still in the feed ([current]), and any notified in the last [NOTIFIED_KEEP_DAYS]
 * days (so an alert missing from one fetch and back in the next is not notified again). At most [NOTIFIED_MAX], newest kept.
 */
fun pruneNotified(notified: Map<String, LocalDateTime>, current: Set<String>, now: LocalDateTime): Map<String, LocalDateTime> {
    val since = now.minusDays(NOTIFIED_KEEP_DAYS)
    return notified.filter { (id, at) -> id in current || at >= since }
        .entries.sortedByDescending { it.value }.take(NOTIFIED_MAX).associate { it.key to it.value }
}

private fun LocalDateTime.minusDays(n: Long) = LocalDateTime(date.minusDays(n), time)

const val NOTIFIED_KEEP_DAYS = 14L
const val NOTIFIED_MAX = 500

/**
 * The background disruption check (Android: an hourly WorkManager job; iOS: a background app refresh).
 *
 * First enable: every alert active then that touches a favourite is notified once (as is every alert touching a
 * favourite added later); after that only new alerts. The ids are recorded before the platform posts, so a post that
 * fails is not retried (better one missed notification than repeats).
 */
class DisruptionWatch(
    private val prefs: Prefs,
    private val repo: Repository,
    private val clock: () -> LocalDateTime = ::nowLocal,
) {
    private val mutex = Mutex()

    /** Refreshes the alerts (unless fetched in the last few minutes), then returns and records the new hits. Never throws (except cancellation). */
    suspend fun check(): List<DisruptionHit> = mutex.withLock {
        if (!prefs.disruptionAlerts.value) return@withLock emptyList()
        // An alert can only match a stop favourite or a line filter; without either the download (and the wake-up) is wasted.
        if (prefs.favorites.value.none { canMatchAlert(it) }) return@withLock emptyList()
        repo.awaitReady()
        repo.refreshAlerts(maxAge = FRESH)
        val alerts = repo.alertStore.alerts.value
        val now = clock()
        val notified = prefs.notifiedAlerts
        val hits = disruptionsToNotify(
            alerts,
            prefs.favorites.value,
            notified.keys,
            now,
            repo.routeLines(alerts.flatMap { it.routeIds }.toSet()),
        )
        val kept = pruneNotified(notified, alerts.map { it.id }.toSet(), now) + hits.associate { it.alert.id to now }
        if (kept != notified) prefs.notifiedAlerts = kept
        Log.i("disruptions", "checked ${alerts.size} alerts: ${hits.size} new for favourites")
        hits
    }

    private companion object {
        /** The job runs about hourly; a copy the app fetched minutes ago is fresh enough. */
        val FRESH = 5.minutes
    }
}
