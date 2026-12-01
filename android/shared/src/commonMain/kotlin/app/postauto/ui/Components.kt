package app.postauto.ui

import app.postauto.resources.*
import app.postauto.core.*
import app.postauto.core.Notice
import org.jetbrains.compose.resources.pluralStringResource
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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

private val busPalette = listOf(
    Color(0xFF2B4C7E), Color(0xFF00796B), Color(0xFF6A3FA0), Color(0xFFAD1457),
    Color(0xFF2E7D32), Color(0xFF0277BD), Color(0xFF8D4E00), Color(0xFF455A64),
)

fun lineColor(line: String?, mode: Mode): Color = when (mode) {
    Mode.TRAIN -> Color(0xFFB71C1C)
    Mode.CABLEWAY -> Color(0xFF00695C)
    Mode.WALK -> Color(0xFF616161)
    else -> busPalette[(line ?: "").hashCode().absoluteValue % busPalette.size]
}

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
        val text = if (live) {
            stringResource(Res.string.live_updated, fetchedAt?.hm() ?: "") + if (stale) " · " + stringResource(Res.string.live_stale) else ""
        } else if (liveLoading) {
            stringResource(Res.string.offline_timetable) + " · " + stringResource(Res.string.live_loading)
        } else {
            stringResource(Res.string.offline_timetable) + (validTo?.let { " · " + stringResource(Res.string.valid_until, it) } ?: "")
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = color)
    }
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
        else -> Text(stringResource(Res.string.on_time), color = StatusColors.onTime(), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun DepartureRow(d: Departure, now: LocalDateTime, live: Boolean, notice: Boolean = false, onClick: () -> Unit) {
    val cd = countdown(now, d.effective)
    val noticeLabel = stringResource(Res.string.notice)
    val desc = buildString {
        append(d.line).append(" → ").append(d.destination).append(", ").append(d.planned.hm())
        if (cd != null) append(", ").append(cd)
        if (notice) append(", ").append(noticeLabel)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = desc }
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (notice) NoticeMark()
                if (d.cancelled) {
                    Text(stringResource(Res.string.cancelled), color = StatusColors.late(), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                } else {
                    DelayText(d.delayMinutes, live)
                }
                d.platform?.let {
                    Text(
                        stringResource(if (d.mode == Mode.TRAIN) Res.string.track else Res.string.platform, it),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (cd != null && !d.cancelled) {
            Text(
                cd,
                style = MaterialTheme.typography.titleMedium.merge(Tabular),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
fun ConnectionRow(c: Connection, now: LocalDateTime, live: Boolean, notice: Boolean = false, onClick: () -> Unit) {
    val dep = c.departure
    val arr = c.arrival
    val depPlanned = dep.planned ?: return
    val arrPlanned = arr.planned ?: return
    val cd = countdown(now, dep.estimated ?: depPlanned)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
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
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                c.legs.filter { it.mode != Mode.WALK || c.legs.size == 1 }.forEach { LineBadge(it.line, it.mode) }
                if (notice) NoticeMark(Modifier.align(Alignment.CenterVertically))
                if (c.cancelled) {
                    Text(stringResource(Res.string.cancelled), color = StatusColors.late(), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                } else {
                    val delay = dep.estimated?.let { between(depPlanned, it).inWholeMinutes }
                    DelayText(delay, live)
                }
            }
            c.legs.firstOrNull { it.mode != Mode.WALK }?.from?.platform?.let {
                val mode = c.legs.first { l -> l.mode != Mode.WALK }.mode
                Text(
                    stringResource(if (mode == Mode.TRAIN) Res.string.track else Res.string.platform, it),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (cd != null && !c.cancelled) {
            Text(cd, style = MaterialTheme.typography.titleMedium.merge(Tabular), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
fun NoticeMark(modifier: Modifier = Modifier) {
    Icon(Icons.Default.Warning, stringResource(Res.string.notice), modifier.size(16.dp), tint = StatusColors.late())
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
                        pluralStringResource(Res.plurals.notices, notices.size, notices.size)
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
                    stringResource(if (open) Res.string.collapse else Res.string.expand),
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
