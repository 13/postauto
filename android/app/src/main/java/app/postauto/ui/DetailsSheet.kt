package app.postauto.ui

import app.postauto.presentation.*
import app.postauto.R
import app.postauto.core.*
import app.postauto.data.Reminder
import app.postauto.data.VehicleView
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.StopTime
import kotlinx.datetime.LocalDateTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailsSheet(
    d: Details,
    now: LocalDateTime,
    live: Boolean,
    onDismiss: () -> Unit,
    reminder: Reminder? = null,
    activeReminders: Set<String> = emptySet(),
    onToggleReminder: (Reminder) -> Unit = {},
    /** The get-off alarm for where a connection ends, offered as a button. */
    destinationReminder: Reminder? = null,
    /** The get-off alarm for a stop (ride leg index, stop), offered when the stop is tapped; null: none. */
    arrivalReminderFor: ((Int, StopTime) -> Reminder?)? = null,
    /** The map was opened: a departure's way along the streets is fetched then. */
    onMapOpened: () -> Unit = {},
    /** The map was closed: the line's other vehicles are no longer fetched. */
    onMapClosed: () -> Unit = {},
    /** The board's notices, for the map's stop cards. */
    notices: List<Notice> = emptyList(),
    /** "Departures from here" on a stop of the map; null: not offered. */
    onDeparturesFrom: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val words = rideWords()
    val shareTitle = stringResource(R.string.share)
    val noCalendar = stringResource(R.string.no_calendar_app)
    var denied by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf<Reminder?>(null) }
    val ask = rememberNotificationPermission { granted ->
        denied = !granted
        if (granted) asking?.let(onToggleReminder)
        asking = null
    }
    // Setting a reminder asks for notifications first (Android 13+); removing one never does.
    val toggle = { r: Reminder ->
        if (r.key !in activeReminders && ask != null) {
            asking = r
            ask()
        } else {
            onToggleReminder(r)
        }
    }
    // Positions come with the stops; the button appears once two of them are known.
    var showMap by remember { mutableStateOf(false) }
    // While the map is open it is redrawn every second: the ages tick and the rider's bus moves on between reports.
    val tick by androidx.compose.runtime.produceState(nowLocal(), showMap) {
        while (showMap) {
            kotlinx.coroutines.delay(1000)
            value = nowLocal()
        }
    }
    val map = remember(d, tick) { rideMap(d, tick) }
    if (showMap && map != null) {
        RideMapDialog(
            d, map, stringResource(R.string.map), { showMap = false; onMapClosed() },
            live = live || d.departure?.tracked == true,
            notices = notices,
            activeReminders = activeReminders,
            arrivalReminderFor = arrivalReminderFor,
            onToggleReminder = toggle,
            onDeparturesFrom = onDeparturesFrom,
        )
    }
    // Always fully expanded: with a half-height stop the sheet sized itself to the first, short content (stops still
    // loading), opened fully expanded, then dropped to half when the stop list arrived and outgrew half the screen.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
            item(key = "actions") {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { shareText(context, shareText(d, words), shareTitle) }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(shareTitle, maxLines = 1)
                    }
                    val event = calendarEvent(d, words)
                    OutlinedButton(
                        onClick = { if (event != null && !addToCalendar(context, event)) Toast.makeText(context, noCalendar, Toast.LENGTH_SHORT).show() },
                        enabled = event != null,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.DateRange, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.add_to_calendar), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (map != null) {
                item(key = "map") {
                    OutlinedButton(onClick = { showMap = true; onMapOpened() }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                        Icon(Icons.Default.Place, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.map))
                    }
                }
            }
            if (reminder != null) {
                val active = reminder.key in activeReminders
                item(key = "reminder") {
                    ReminderButton(
                        if (active) stringResource(R.string.reminder_set) else stringResource(R.string.remind_me, reminder.leadMinutes),
                        active,
                    ) { toggle(reminder) }
                }
            }
            if (destinationReminder != null) {
                val active = destinationReminder.key in activeReminders
                item(key = "getoff") {
                    ReminderButton(
                        stringResource(if (active) R.string.get_off_alarm_set else R.string.get_off_alarm, destinationReminder.stationName),
                        active,
                    ) { toggle(destinationReminder) }
                }
            }
            if (denied) {
                item(key = "denied") {
                    Text(
                        stringResource(R.string.reminder_no_permission),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
            if (arrivalReminderFor != null && d.departure != null && !d.loading) {
                item(key = "getoff-hint") {
                    Text(
                        stringResource(R.string.get_off_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                    )
                }
            }
            val legs = if (d.legs.isEmpty()) listOfNotNull(d.title?.let { it to emptyList<StopTime>() }) else d.legs
            legs.forEachIndexed { li, (leg, stops) ->
                if (li > 0) {
                    val prev = legs[li - 1].first
                    val wait = prev.to.planned?.let { a -> leg.from.planned?.let { between(a, it) } }
                    if (leg.mode != Mode.WALK && prev.mode != Mode.WALK) {
                        item(key = "t$li") {
                            Text(
                                stringResource(R.string.transfer) + (wait?.let { " · " + it.inWholeMinutes + " min" } ?: ""),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 88.dp, top = 4.dp, bottom = 4.dp),
                            )
                        }
                    }
                }
                item(key = "h$li") { LegHeader(leg) }
                if (leg.mode == Mode.WALK) return@forEachIndexed
                val shown = stops.ifEmpty { listOf(leg.from, leg.to).filter { it.planned != null } }
                val color = lineColor(leg.line, leg.mode)
                val vehicle = d.vehicles[li]
                if (vehicle != null) {
                    item(key = "v$li") { VehicleSummary(vehicle, leg.mode) }
                }
                val vehicleAt = vehicle?.let { vehicleStopIndex(shown, it.state) }
                val stopped = vehicle?.state?.status == VehicleStatus.STOPPED_AT
                // Estimates also from backup delays (GTFS-RT) on a timetable board, as the row showed them.
                val legLive = live || d.departure?.tracked == true || leg.tracked
                itemsIndexed(shown, key = { i, _ -> "s$li-$i" }) { i, st ->
                    val alarm = if (i > 0) arrivalReminderFor?.invoke(li, st) else null
                    var menu by remember { mutableStateOf(false) }
                    Column(if (alarm != null) Modifier.clickable { menu = true } else Modifier) {
                        if (!stopped && i == vehicleAt) VehicleBetween(leg.mode, color, first = i == 0)
                        Box {
                            StopRow(
                                st, leg.mode, first = i == 0, last = i == shown.lastIndex, color = color, live = legLive,
                                vehicleMode = leg.mode.takeIf { stopped && i == vehicleAt },
                                alarm = alarm != null && alarm.key in activeReminders,
                            )
                            if (alarm != null) {
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    val active = alarm.key in activeReminders
                                    DropdownMenuItem(
                                        text = { Text(stringResource(if (active) R.string.get_off_remove else R.string.get_off_alarm, alarm.stationName)) },
                                        leadingIcon = { Icon(Icons.Default.Notifications, null) },
                                        onClick = {
                                            menu = false
                                            toggle(alarm)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                if (stops.isEmpty() && !d.loading && leg.stops.isEmpty() && shown.size < 2) {
                    item(key = "n$li") {
                        Text(
                            stringResource(R.string.no_stop_list),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                        )
                    }
                }
            }
            if (d.loading) {
                item {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp)) }
                }
            }
        }
    }
}

@Composable
private fun ReminderButton(label: String, active: Boolean, onClick: () -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        if (active) {
            FilledTonalButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Notifications, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(label)
            }
        } else {
            OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Notifications, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(label)
            }
        }
    }
}

@Composable
private fun LegHeader(leg: Leg) {
    Row(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (leg.mode == Mode.WALK) {
            Icon(AppIcons.Walk, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            val mins = leg.from.planned?.let { a -> leg.to.planned?.let { between(a, it).inWholeMinutes } }
            Text(
                stringResource(R.string.walk) + (mins?.let { " · $it min" } ?: "") + " → " + leg.to.name,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LineBadge(leg.line, leg.mode)
            Spacer(Modifier.width(12.dp))
            Text(leg.direction, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false))
            if (leg.wheelchair == true || leg.bikes == true) {
                Spacer(Modifier.width(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { AccessMarks(leg.wheelchair, leg.bikes, size = 18.dp) }
            }
            leg.strike?.let {
                Spacer(Modifier.width(8.dp))
                StrikeChip(it)
            }
            if (leg.cancelled) {
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.cancelled), color = StatusColors.late(), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun VehicleSummary(v: VehicleView, mode: Mode) {
    val name = stringResource(
        when (mode) {
            Mode.TRAIN -> R.string.vehicle_train
            Mode.CABLEWAY -> R.string.vehicle_cableway
            else -> R.string.vehicle_bus
        },
    )
    val line = when (vehicleLine(v)) {
        VehicleLine.STOPS_AWAY -> pluralStringResource(R.plurals.vehicle_stops_away, v.stopsAway, name, v.stopsAway)
        VehicleLine.AT -> stringResource(R.string.vehicle_at, name, v.state.name)
        VehicleLine.HEADING -> stringResource(R.string.vehicle_heading, name, v.state.name)
    }
    val text = if (positionIsOld(v.state)) line + " " + stringResource(R.string.position_time, v.state.at.hm()) else line
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
    )
}

/** The vehicle on the line between the previous stop and the one it is heading to. */
@Composable
private fun VehicleBetween(mode: Mode, color: Color, first: Boolean) {
    Row(Modifier.fillMaxWidth().height(28.dp).padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(48.dp))
        Box(Modifier.width(24.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val cx = size.width / 2
                drawLine(color, Offset(cx, if (first) size.height / 2 else 0f), Offset(cx, size.height), 4.dp.toPx())
            }
            VehicleMark(mode, color)
        }
    }
}

@Composable
private fun VehicleMark(mode: Mode, color: Color) {
    Box(Modifier.size(22.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
        Icon(mode.icon(), null, tint = Color.White, modifier = Modifier.size(14.dp))
    }
}

@Composable
private fun StopRow(
    st: StopTime, mode: Mode, first: Boolean, last: Boolean, color: Color, live: Boolean, vehicleMode: Mode? = null, alarm: Boolean = false,
) {
    val planned = (if (last) st.arrPlanned ?: st.depPlanned else st.depPlanned ?: st.arrPlanned)
    val est = if (last) st.arrEstimated ?: st.depEstimated else st.depEstimated ?: st.arrEstimated
    val endpoint = first || last
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(48.dp)) {
            if (planned != null) TimeWithDelay(planned, if (live) est else null, cancelled = false, big = false)
        }
        Box(Modifier.width(24.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val cx = size.width / 2
                val cy = size.height / 2
                val stroke = 4.dp.toPx()
                if (!first) drawLine(color, Offset(cx, 0f), Offset(cx, cy), stroke)
                if (!last) drawLine(color, Offset(cx, cy), Offset(cx, size.height), stroke)
                val r = if (endpoint) 7.dp.toPx() else 4.5.dp.toPx()
                drawCircle(color, r, Offset(cx, cy))
                if (endpoint) drawCircle(Color.White, r - 3.dp.toPx(), Offset(cx, cy))
            }
            // Drawn over the stop dot: the vehicle is standing at this stop.
            if (vehicleMode != null) VehicleMark(vehicleMode, color)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(vertical = if (endpoint) 10.dp else 6.dp), verticalArrangement = Arrangement.Center) {
            Text(
                st.name,
                style = if (endpoint) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                fontWeight = if (endpoint) FontWeight.SemiBold else FontWeight.Normal,
            )
            st.platform?.takeIf { endpoint }?.let {
                val changed = platformChanged(it, st.plannedPlatform)
                Text(
                    platformLabel(mode, it, st.plannedPlatform),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (changed) StatusColors.late() else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // A get-off alarm is set for this stop.
        if (alarm) Icon(Icons.Default.Notifications, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
    }
}
