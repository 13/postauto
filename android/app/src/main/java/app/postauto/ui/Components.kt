package app.postauto.ui

import app.postauto.presentation.*
import app.postauto.R
import app.postauto.core.*
import app.postauto.core.Notice
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.animateContentSize
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.postauto.core.Connection
import app.postauto.core.Departure
import app.postauto.core.Mode
import app.postauto.core.Source
import kotlinx.datetime.LocalDateTime
import kotlin.math.absoluteValue

fun Mode.icon(): ImageVector = when (this) {
    Mode.TRAIN -> AppIcons.Train
    Mode.CABLEWAY -> AppIcons.CableCar
    Mode.WALK -> AppIcons.Walk
    else -> AppIcons.Bus
}

fun lineColor(line: String?, mode: Mode): Color = Color(lineColorArgb(line, mode))

@Composable
fun LineBadge(line: String?, mode: Mode, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(lineColor(line, mode))
            .defaultMinSize(minWidth = 48.dp)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(mode.icon(), null, tint = Color.White, modifier = Modifier.size(14.dp))
        if (!line.isNullOrBlank()) {
            Spacer(Modifier.width(3.dp))
            Text(line, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, style = Tabular)
        }
    }
}

@Composable
fun SourceBadge(
    source: Source?,
    fetchedAt: LocalDateTime?,
    validTo: String?,
    modifier: Modifier = Modifier,
    liveLoading: Boolean = false,
    stale: Boolean = false,
    delaysAt: LocalDateTime? = null,
) {
    if (source == null) return
    val live = source == Source.LIVE
    val color = if (live && !stale) StatusColors.onTime() else MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (!live && liveLoading) {
            CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp, color = color)
        } else if (live) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        } else {
            Icon(AppIcons.CloudOff, null, tint = color, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.width(6.dp))
        Text(sourceText(source, fetchedAt, validTo, liveLoading, stale, delaysAt), style = MaterialTheme.typography.labelMedium, color = color)
    }
}

/** Where the times on screen come from: "Live · 15:27", "Offline timetable · until 31.12.26" … (also in share images). */
@Composable
fun sourceText(
    source: Source,
    fetchedAt: LocalDateTime?,
    validTo: String?,
    liveLoading: Boolean = false,
    stale: Boolean = false,
    delaysAt: LocalDateTime? = null,
): String = if (source == Source.LIVE) {
    stringResource(R.string.live_updated, fetchedAt?.hm() ?: "") + if (stale) " · " + stringResource(R.string.live_stale) else ""
} else if (liveLoading) {
    stringResource(R.string.offline_timetable) + " · " + stringResource(R.string.live_loading)
} else {
    (if (delaysAt != null) stringResource(R.string.offline_with_delays, delaysAt.hm()) else stringResource(R.string.offline_timetable)) + (validTo?.let { " · " + stringResource(R.string.valid_until, it) } ?: "")
}

/** Planned time, plus the real time if it differs (struck-through planned time). */
@Composable
fun TimeWithDelay(planned: LocalDateTime, estimated: LocalDateTime?, cancelled: Boolean, big: Boolean = true) {
    val style = if (big) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge
    val delay = estimated?.let { between(planned, it).inWholeMinutes } ?: 0
    Column {
        if (estimated != null && delay != 0L && !cancelled) {
            Text(estimated.hm(), style = style.merge(Tabular), color = StatusColors.late(), fontWeight = FontWeight.SemiBold)
            Text(
                planned.hm(),
                style = MaterialTheme.typography.labelMedium.merge(Tabular),
                textDecoration = TextDecoration.LineThrough,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                planned.hm(),
                style = style.merge(Tabular),
                fontWeight = FontWeight.SemiBold,
                textDecoration = if (cancelled) TextDecoration.LineThrough else null,
                color = if (cancelled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
fun DelayText(minutes: Long?, live: Boolean) {
    when {
        minutes == null || !live -> {}
        minutes > 0 -> Text("+$minutes", color = StatusColors.late(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        minutes < 0 -> Text("$minutes", color = StatusColors.onTime(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        else -> Text(stringResource(R.string.on_time), color = StatusColors.onTime(), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun NoLiveDataText() {
    Text(stringResource(R.string.no_live_data), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** "Platform 5" / "Track 5", or "Platform 5 (instead of 3)" in the warning colour when the platform changed. */
@Composable
fun PlatformText(mode: Mode, platform: String, plannedPlatform: String?) {
    val changed = platformChanged(platform, plannedPlatform)
    Text(
        platformLabel(mode, platform, plannedPlatform),
        style = MaterialTheme.typography.labelMedium,
        color = if (changed) StatusColors.late() else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun platformLabel(mode: Mode, platform: String, plannedPlatform: String?): String = when {
    platformChanged(platform, plannedPlatform) ->
        stringResource(if (mode == Mode.TRAIN) R.string.track_changed else R.string.platform_changed, platform, plannedPlatform.orEmpty())
    else -> stringResource(if (mode == Mode.TRAIN) R.string.track else R.string.platform, platform)
}

@Composable
fun DepartureRow(
    d: Departure,
    now: LocalDateTime,
    live: Boolean,
    timeChosen: Boolean,
    notice: Boolean = false,
    /** The ⚠ or the strike chip was tapped: show the notices behind them; null: not tappable. */
    onNotices: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val cd = countdown(now, d.effective)
    val gone = !d.cancelled && departed(now, d.effective)
    val departedLabel = stringResource(R.string.departed_short)
    val noticeLabel = stringResource(R.string.notice)
    val noLive = showNoLiveData(d.tracked, d.cancelled, d.effective, now, live, timeChosen)
    val noLiveLabel = stringResource(R.string.no_live_data)
    val platformDesc = d.platform?.let { platformLabel(d.mode, it, d.plannedPlatform) }
    val wheelchairLabel = stringResource(R.string.wheelchair_accessible)
    val bikesLabel = stringResource(R.string.bikes_allowed)
    val strikeLabel = d.strike?.let { strikeDescription(it) }
    val desc = buildString {
        append(d.line).append(" → ").append(d.destination).append(", ").append(d.planned.hm())
        if (cd != null) append(", ").append(cd)
        if (gone) append(", ").append(departedLabel)
        if (noLive) append(", ").append(noLiveLabel)
        if (platformDesc != null) append(", ").append(platformDesc)
        if (d.wheelchair == true) append(", ").append(wheelchairLabel)
        if (d.bikes == true) append(", ").append(bikesLabel)
        if (strikeLabel != null) append(", ").append(strikeLabel)
        if (notice) append(", ").append(noticeLabel)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = desc }
            .alpha(if (gone) DEPARTED_ALPHA else 1f)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(64.dp)) { TimeWithDelay(d.planned, d.estimated, d.cancelled) }
        LineBadge(d.line, d.mode)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                d.destination,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textDecoration = if (d.cancelled) TextDecoration.LineThrough else null,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                NoticeBadges(notice, d.strike, onNotices)
                if (d.cancelled) {
                    Text(stringResource(R.string.cancelled), color = StatusColors.late(), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                } else if (noLive) {
                    NoLiveDataText()
                } else {
                    DelayText(d.delayMinutes, live || d.tracked)
                }
                d.platform?.let { PlatformText(d.mode, it, d.plannedPlatform) }
                AccessMarks(d.wheelchair, d.bikes)
            }
        }
        RowClock(cd, gone, d.cancelled)
    }
}

/**
 * "From → To" on one line when it fits; otherwise "From" and "→ To" on two lines, so the break falls between the two
 * names, never inside one. A name too long for a line by itself takes up to [maxLinesPerName] lines, then ellipsis.
 * Without [to], just [from].
 */
@Composable
fun FromToText(
    from: String,
    to: String?,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    maxLinesPerName: Int = 2,
) {
    if (to == null) {
        Text(from, modifier, color = color, style = style, maxLines = maxLinesPerName, overflow = TextOverflow.Ellipsis)
        return
    }
    val oneLine = "$from → $to"
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier) {
        val max = constraints.maxWidth
        val fits = remember(oneLine, style, max, measurer) {
            max == Constraints.Infinity || measurer.measure(oneLine, style, softWrap = false, maxLines = 1).size.width <= max
        }
        if (fits) {
            Text(oneLine, color = color, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else {
            Column {
                Text(from, color = color, style = style, maxLines = maxLinesPerName, overflow = TextOverflow.Ellipsis)
                Text("→\u00A0$to", color = color, style = style, maxLines = maxLinesPerName, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A board's day header ("Yesterday, Fri, Dec 4", "Today"), above the first row of each day when rows span days. */
@Composable
fun DayHeader(label: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().semantics { heading() }) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
    }
}

/** Departed rows are drawn at this opacity. */
private const val DEPARTED_ALPHA = 0.5f

/** The end of a board row: the countdown ("8 min", "now"), "departed" once it has left, or nothing. */
@Composable
private fun RowClock(countdown: String?, departed: Boolean, cancelled: Boolean) {
    when {
        cancelled -> {}
        departed -> Text(
            stringResource(R.string.departed_short),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        countdown != null -> Text(
            countdown,
            style = MaterialTheme.typography.titleMedium.merge(Tabular),
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
fun ConnectionRow(
    c: Connection,
    now: LocalDateTime,
    live: Boolean,
    timeChosen: Boolean,
    notice: Boolean = false,
    /** As in [DepartureRow]. */
    onNotices: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val dep = c.departure
    val arr = c.arrival
    val depPlanned = dep.planned ?: return
    val arrPlanned = arr.planned ?: return
    val cd = countdown(now, dep.estimated ?: depPlanned)
    val gone = !c.cancelled && departed(now, dep.estimated ?: depPlanned)
    val firstRide = c.legs.firstOrNull { it.mode != Mode.WALK }
    val tracked = firstRide?.tracked ?: false
    val noLive = showNoLiveData(tracked, c.cancelled, dep.estimated ?: depPlanned, now, live, timeChosen)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .alpha(if (gone) DEPARTED_ALPHA else 1f)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TimeWithDelay(depPlanned, dep.estimated, c.cancelled)
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                TimeWithDelay(arrPlanned, arr.estimated, c.cancelled)
                Spacer(Modifier.width(12.dp))
                Column {
                    c.duration?.let {
                        Text(durationText(it), style = MaterialTheme.typography.labelLarge)
                    }
                    Text(
                        transfersText(c.transfers),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.size(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                // "221 › 🚶 3 min": rides and walks in order, like the official STA app; a walk is not a change.
                rowParts(c).forEachIndexed { i, p ->
                    if (i > 0) {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    if (p.walk) WalkChip(p.walkMinutes) else LineBadge(p.leg.line, p.leg.mode)
                }
                NoticeBadges(notice, c.strike, onNotices)
                if (c.cancelled) {
                    Text(stringResource(R.string.cancelled), color = StatusColors.late(), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                } else if (noLive) {
                    NoLiveDataText()
                } else {
                    val delay = dep.estimated?.let { between(depPlanned, it).inWholeMinutes }
                    DelayText(delay, live || tracked)
                }
            }
            firstRide?.from?.platform?.let { PlatformText(firstRide.mode, it, firstRide.from.plannedPlatform) }
        }
        RowClock(cd, gone, c.cancelled)
    }
}

/** A walk within a connection's row: the walk icon and its minutes ("🚶 3 min"), read out as "3 minutes on foot". */
@Composable
fun WalkChip(minutes: Int?, modifier: Modifier = Modifier) {
    val desc = minutes?.let { stringResource(R.string.walk_exact_desc, it) } ?: stringResource(R.string.walk)
    Row(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 6.dp, vertical = 3.dp)
            .semantics(mergeDescendants = true) { contentDescription = desc },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(AppIcons.Walk, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
        if (minutes != null) {
            Spacer(Modifier.width(2.dp))
            Text(
                stringResource(R.string.minutes_short, minutes),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 14.sp,
                maxLines = 1,
                style = Tabular,
            )
        }
    }
}

/**
 * The walk above the connections: "Walk · ~12 min · 950 m" ("~" when estimated), and for "arrive by" when to set off.
 * Not a departure: no countdown and no live state. Read out as one item ("12 minutes on foot, 950 m").
 */
@Composable
fun WalkRow(w: Walk, arriveBy: Boolean, onClick: () -> Unit) {
    val distance = formatDistance(w.meters, stringResource(R.string.decimal_separator))
    val minutes = if (w.estimated) stringResource(R.string.walk_minutes_approx, w.minutes) else stringResource(R.string.minutes_short, w.minutes)
    val leaveBy = w.leaves?.takeIf { arriveBy }?.let { stringResource(R.string.walk_leave_by, it.hm()) }
    val desc = listOfNotNull(
        stringResource(R.string.walk),
        if (w.estimated) stringResource(R.string.walk_approx_desc, w.minutes) else stringResource(R.string.walk_exact_desc, w.minutes),
        distance,
        leaveBy,
    ).joinToString(", ")
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = desc }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(AppIcons.Walk, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.walk) + " · " + minutes + " · " + distance,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            leaveBy?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Small wheelchair and bike icons, each only when the ride says yes. */
@Composable
fun AccessMarks(wheelchair: Boolean?, bikes: Boolean?, size: androidx.compose.ui.unit.Dp = 16.dp) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    if (wheelchair == true) Icon(AppIcons.Accessible, stringResource(R.string.wheelchair_accessible), Modifier.size(size), tint = tint)
    if (bikes == true) Icon(AppIcons.Bike, stringResource(R.string.bikes_allowed), Modifier.size(size), tint = tint)
}

/** Accessibility text of a strike badge ("Strike: may be cancelled"). */
@Composable
fun strikeDescription(s: StrikeStatus): String = stringResource(
    when (s) {
        StrikeStatus.GUARANTEED -> R.string.strike_guaranteed_desc
        StrikeStatus.MAY_BE_CANCELLED -> R.string.strike_may_be_cancelled_desc
    },
)

/**
 * "Guaranteed" (on-time green) or "May be cancelled" (the warning colour of delays) during a strike. With [onClick] a
 * button (at least 48 dp to touch) that opens the strike notice.
 */
@Composable
fun StrikeChip(s: StrikeStatus, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val guaranteed = s == StrikeStatus.GUARANTEED
    val color = if (guaranteed) StatusColors.onTime() else StatusColors.late()
    val desc = strikeDescription(s)
    val showLabel = stringResource(R.string.show_notice)
    Text(
        stringResource(if (guaranteed) R.string.strike_guaranteed else R.string.strike_may_be_cancelled),
        color = color,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        modifier = modifier
            .then(if (onClick != null) Modifier.minimumInteractiveComponentSize() else Modifier)
            .semantics { contentDescription = desc }
            .clip(RoundedCornerShape(6.dp))
            .then(if (onClick != null) Modifier.clickable(onClickLabel = showLabel, role = Role.Button, onClick = onClick) else Modifier)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

/** The ⚠ of a ride with a notice; with [onClick] a button (at least 48 dp to touch) that opens the notices. */
@Composable
fun NoticeMark(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    if (onClick == null) {
        Icon(Icons.Default.Warning, stringResource(R.string.notice), modifier.size(16.dp), tint = StatusColors.late())
        return
    }
    Box(
        modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .clickable(onClickLabel = stringResource(R.string.show_notice), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Default.Warning, stringResource(R.string.notice), Modifier.size(16.dp), tint = StatusColors.late())
    }
}

/**
 * A row's ⚠ ([notice]) and strike chip ([strike]) side by side; with [onClick] one button (at least 48 dp to touch)
 * that opens the notices behind them. Nothing when there is neither.
 */
@Composable
fun NoticeBadges(notice: Boolean, strike: StrikeStatus?, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    if (!notice && strike == null) return
    if (onClick == null) {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (notice) NoticeMark()
            strike?.let { StrikeChip(it) }
        }
        return
    }
    // The badges keep their own small size so the row's line height and alignment stay as without a button; an
    // invisible 48 dp touch target is laid over them, overflowing the badges without taking layout space.
    val desc = listOfNotNull(
        if (notice) stringResource(R.string.notice) else null,
        strike?.let { strikeDescription(it) },
    ).joinToString(", ")
    Box(modifier) {
        Row(
            Modifier.clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (notice) NoticeMark()
            strike?.let { StrikeChip(it) }
        }
        Box(
            Modifier
                .matchParentSize()
                .overflowingTouchTarget()
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClickLabel = stringResource(R.string.show_notice), role = Role.Button, onClick = onClick)
                .semantics { contentDescription = desc },
        )
    }
}

/**
 * At least 48 × 48 dp to touch, centred on the element, while the layout keeps the element's own size: the extra
 * area overflows into the surroundings (Compose delivers touches outside a parent's bounds to such children).
 */
private fun Modifier.overflowingTouchTarget(): Modifier = layout { measurable, constraints ->
    val min = 48.dp.roundToPx()
    val w = maxOf(constraints.maxWidth, min)
    val h = maxOf(constraints.maxHeight, min)
    val placeable = measurable.measure(Constraints.fixed(w, h))
    layout(constraints.maxWidth, constraints.maxHeight) {
        placeable.place((constraints.maxWidth - w) / 2, (constraints.maxHeight - h) / 2)
    }
}

/** The full text of [notices] (a tapped ⚠ or strike chip); a strike's guaranteed hours are emphasised. */
@Composable
fun NoticesDialog(notices: List<Notice>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Warning, null, tint = StatusColors.late()) },
        title = { Text(pluralStringResource(R.plurals.notices, notices.size, notices.size)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val emphasis = SpanStyle(fontWeight = FontWeight.Bold, color = StatusColors.onTime(), background = StatusColors.onTime().copy(alpha = 0.12f))
                notices.map(::noticeText).forEachIndexed { i, n ->
                    if (i > 0) Spacer(Modifier.size(16.dp))
                    if (n.lines.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            n.lines.take(6).forEach { LineBadge(it, Mode.BUS) }
                        }
                        Spacer(Modifier.size(6.dp))
                    }
                    Text(n.title, style = MaterialTheme.typography.titleSmall)
                    if (n.text.isNotBlank()) {
                        Spacer(Modifier.size(4.dp))
                        Text(
                            buildAnnotatedString {
                                var at = 0
                                for (h in n.highlights) {
                                    append(n.text.substring(at, h.start))
                                    withStyle(emphasis) { append(n.text.substring(h.start, h.end)) }
                                    at = h.end
                                }
                                append(n.text.substring(at))
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}

/** Service notices from the live data: first title visible, everything on tap. */
@Composable
fun NoticesCard(notices: List<Notice>, modifier: Modifier = Modifier) {
    if (notices.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    Surface(
        modifier = modifier.fillMaxWidth().animateContentSize(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        onClick = { open = !open },
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
                Spacer(Modifier.width(12.dp))
                Text(
                    if (open || notices.size == 1) {
                        pluralStringResource(R.plurals.notices, notices.size, notices.size)
                    } else {
                        notices.first().title
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    maxLines = if (open) 3 else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    stringResource(if (open) R.string.collapse else R.string.expand),
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            if (!open && notices.size == 1) {
                Text(
                    notices.first().title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 36.dp, top = 2.dp),
                )
            }
            if (open) {
                notices.forEach { n ->
                    Spacer(Modifier.size(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        n.lines.take(6).forEach { LineBadge(it, Mode.BUS) }
                    }
                    Spacer(Modifier.size(4.dp))
                    Text(n.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
                    if (n.text.isNotBlank() && n.text != n.title) {
                        Text(n.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
                    }
                }
            }
        }
    }
}

@Composable
fun InfoCard(
    icon: ImageVector,
    title: String,
    body: String?,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                Spacer(Modifier.width(12.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            body?.let {
                Spacer(Modifier.size(6.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            action?.let {
                Spacer(Modifier.size(8.dp))
                it()
            }
        }
    }
}
