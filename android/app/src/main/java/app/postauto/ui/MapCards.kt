package app.postauto.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.postauto.R
import app.postauto.core.Mode
import app.postauto.data.Reminder
import app.postauto.presentation.BusRelation
import app.postauto.presentation.MapCard
import app.postauto.presentation.StopRole
import app.postauto.presentation.platformChanged

/*
 * The card of a tapped map element: at the bottom, over the map, which stays usable; X or a tap on empty map closes it.
 */

@Composable
fun MapCardSurface(onClose: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier.fillMaxWidth().padding(12.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        shadowElevation = 6.dp,
    ) {
        Box {
            Column(Modifier.padding(start = 16.dp, end = 48.dp, top = 14.dp, bottom = 10.dp)) { content() }
            IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd)) {
                Icon(Icons.Default.Close, stringResource(R.string.map_close))
            }
        }
    }
}

/** What "your bus" is called: the bus, else the ride (train, cable car). */
@Composable
private fun ownName(mode: Mode) = stringResource(if (mode == Mode.BUS) R.string.map_your_bus else R.string.map_your_vehicle)

@Composable
private fun ageText(secs: Long) =
    if (secs >= 60) stringResource(R.string.map_updated_minutes, secs / 60) else stringResource(R.string.map_updated_seconds, secs)

/**
 * A stop: name, platform, when the ride is there (live, delay coloured), its part in the ride, where the rider's bus
 * is, the line's notices; actions: its departures, the get-off alert ([alarm], [alarmSet]), centre the map.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StopCardContent(
    c: MapCard.Stop,
    live: Boolean,
    alarm: Reminder?,
    alarmSet: Boolean,
    onToggleAlarm: (Reminder) -> Unit,
    onDepartures: ((String) -> Unit)?,
    onCentre: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(Color(c.colorArgb)))
        Spacer(Modifier.width(10.dp))
        Text(c.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
    }
    c.platform?.let {
        val changed = platformChanged(it, c.plannedPlatform)
        Text(
            platformLabel(c.mode, it, c.plannedPlatform),
            style = MaterialTheme.typography.labelMedium,
            color = if (changed) StatusColors.late() else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 22.dp),
        )
    }
    when (c.role) {
        StopRole.BOARD -> RoleText(stringResource(R.string.map_board_here))
        StopRole.ALIGHT -> RoleText(stringResource(R.string.map_get_off_here))
        else -> {}
    }
    c.time?.let { t ->
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(if (c.arrival) R.string.map_arrives else R.string.map_departs),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            TimeWithDelay(t, if (live) c.estimated else null, cancelled = false, big = false)
        }
    }
    c.bus?.let { b ->
        val name = ownName(c.mode)
        Text(
            when (b) {
                BusRelation.At -> stringResource(R.string.map_bus_here, name)
                BusRelation.Passed -> stringResource(R.string.map_bus_passed, name)
                is BusRelation.Away -> pluralStringResource(R.plurals.vehicle_stops_away, b.stops, name, b.stops)
            },
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    c.notices.forEach { n ->
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Default.Warning, stringResource(R.string.notice), Modifier.size(16.dp).padding(top = 2.dp), tint = MaterialTheme.colorScheme.error)
            Spacer(Modifier.width(6.dp))
            Text(n.title.ifBlank { n.text }, style = MaterialTheme.typography.bodySmall, maxLines = 2)
        }
    }
    FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onDepartures != null && c.stationId != null && c.role != StopRole.PLACE) {
            AssistChip(onClick = { onDepartures(c.stationId!!) }, label = { Text(stringResource(R.string.map_departures_here)) })
        }
        if (alarm != null) {
            AssistChip(
                onClick = { onToggleAlarm(alarm) },
                label = { Text(stringResource(if (alarmSet) R.string.get_off_remove else R.string.get_off_alarm, alarm.stationName)) },
                leadingIcon = {
                    Icon(
                        Icons.Default.Notifications, null, Modifier.size(AssistChipDefaults.IconSize),
                        tint = if (alarmSet) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
        }
        AssistChip(
            onClick = onCentre,
            label = { Text(stringResource(R.string.map_centre)) },
            leadingIcon = { Icon(AppIcons.MyLocation, null, Modifier.size(AssistChipDefaults.IconSize)) },
        )
    }
}

@Composable
private fun RoleText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 4.dp),
    )
}

/**
 * A vehicle: line and destination, "Your bus", where it drives to, how old its position is (ticking), the delay of
 * the rider's own; actions: follow it (own) and centre the map.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VehicleCardContent(c: MapCard.Vehicle, following: Boolean, onFollow: (Boolean) -> Unit, onCentre: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        LineBadge(c.line, c.mode)
        Spacer(Modifier.width(10.dp))
        Text(
            c.destination ?: "",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            modifier = Modifier.semantics { heading() },
        )
    }
    if (c.own) {
        Surface(
            Modifier.padding(top = 6.dp),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Text(
                ownName(c.mode),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
    c.towards?.let {
        Text(
            stringResource(if (c.atStop) R.string.map_stands_at else R.string.map_towards, it),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    if (c.own) {
        c.delayMinutes?.let { m ->
            Text(
                when {
                    m > 0 -> stringResource(R.string.map_late, m)
                    m < 0 -> stringResource(R.string.map_early, -m)
                    else -> stringResource(R.string.on_time)
                },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (m > 0) StatusColors.late() else StatusColors.onTime(),
            )
        }
    }
    if (c.fromTimes) {
        // No GPS: where its live times put it.
        Text(
            stringResource(R.string.estimated_position).replaceFirstChar { it.titlecase() } + " · " + stringResource(R.string.estimated_position_body),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
    } else {
        Text(
            ageText(c.ageSeconds) + if (c.estimated) " · " + stringResource(R.string.map_estimated) else "",
            style = MaterialTheme.typography.labelMedium,
            color = if (c.stale) StatusColors.late() else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
    FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (c.own) {
            FilterChip(selected = following, onClick = { onFollow(!following) }, label = { Text(stringResource(R.string.map_follow)) })
        }
        AssistChip(
            onClick = onCentre,
            label = { Text(stringResource(R.string.map_centre)) },
            leadingIcon = { Icon(AppIcons.MyLocation, null, Modifier.size(AssistChipDefaults.IconSize)) },
        )
    }
}
