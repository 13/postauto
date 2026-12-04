package app.postauto.presentation

import app.postauto.core.Notice
import app.postauto.core.plusMinutes
import kotlinx.datetime.LocalDateTime

/*
 * Service notices swiped away on the board. Each is remembered by [noticeKey] (which alerts it is made of plus a
 * fingerprint of its words, so an edited notice comes back) until it expires: the end of its validity, or
 * [DISMISS_KEEP_DAYS] after the swipe when it has no known end. The rows keep their ⚠ and strike chips.
 */

/** Without a known end, a dismissed notice stays hidden this long. */
const val DISMISS_KEEP_DAYS = 14L

/** At most this many dismissals are kept (the newest expiries). */
const val DISMISS_MAX = 200

/** Identity and version of a notice: its alert ids (else "-") and an FNV-1a hash of title and text. */
fun noticeKey(n: Notice): String {
    var h = 0x811c9dc5.toInt()
    for (c in n.title + "\n" + n.text) {
        h = h xor c.code
        h *= 0x01000193
    }
    val ids = n.alertIds.sorted().joinToString(",").ifEmpty { "-" }
    return ids + "#" + h.toUInt().toString(16)
}

/** When the dismissal of [n], made at [now], may be forgotten: its validity's last end, else [DISMISS_KEEP_DAYS] on. */
fun dismissalExpiry(n: Notice, now: LocalDateTime): LocalDateTime {
    val ends = n.validity?.map { it.second }
    val last = if (ends.isNullOrEmpty() || ends.any { it == null }) null else ends.filterNotNull().max()
    return last?.takeIf { it > now } ?: now.plusMinutes(DISMISS_KEEP_DAYS * 24 * 60)
}

/** [dismissed] with [notices] added (keyed by [noticeKey], until [dismissalExpiry]), pruned at [now]. */
fun dismissNotices(dismissed: Map<String, LocalDateTime>, notices: List<Notice>, now: LocalDateTime): Map<String, LocalDateTime> =
    pruneDismissed(dismissed + notices.associate { noticeKey(it) to dismissalExpiry(it, now) }, now)

/** [dismissed] without [notices] (undo). */
fun undismissNotices(dismissed: Map<String, LocalDateTime>, notices: List<Notice>): Map<String, LocalDateTime> =
    dismissed - notices.map(::noticeKey).toSet()

/** Expired dismissals dropped; at most [DISMISS_MAX] kept, the longest-lasting ones. */
fun pruneDismissed(dismissed: Map<String, LocalDateTime>, now: LocalDateTime): Map<String, LocalDateTime> =
    dismissed.filter { it.value > now }.entries.sortedByDescending { it.value }.take(DISMISS_MAX).associate { it.key to it.value }

/** The notices of the banner: [notices] that were not swiped away. */
fun undismissed(notices: List<Notice>, dismissed: Map<String, LocalDateTime>): List<Notice> =
    if (dismissed.isEmpty()) notices else notices.filter { noticeKey(it) !in dismissed }
