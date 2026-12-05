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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.border
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.DateRange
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
    val shareWords = shareWords()
    val share = rememberImageSharer()
    val noCalendar = stringResource(R.string.no_calendar_app)
    var denied by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf<Reminder?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val setFor = stringResource(R.string.reminder_set_for, "%s")
    val removed = stringResource(R.string.reminder_removed)
    // "Reminder set for 16:12" / "Reminder removed" after each change.
    val announce = { r: Reminder, set: Boolean ->
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(if (set) setFor.replace("%s", reminderTime(r).hm()) else removed)
        }
        Unit
    }
    val ask = rememberNotificationPermission { granted ->
        denied = !granted
        if (granted) asking?.let { onToggleReminder(it); announce(it, true) }
        asking = null
    }
    // Setting a reminder asks for notifications first (Android 13+); removing one never does.
    val toggle: (Reminder) -> Unit = { r: Reminder ->
        val set = r.key !in activeReminders
        if (set && ask != null) {
            asking = r
            ask()
        } else {
            onToggleReminder(r)
            announce(r, set)
        }
    }
    // The strike notice behind a tapped chip.
    var openNotices by remember { mutableStateOf<List<Notice>?>(null) }
    val strikeNotices = { leg: Leg -> openNotices = rideNotices(notices, listOf(leg), strike = true).ifEmpty { null } }
    openNotices?.let { NoticesDialog(it) { openNotices = null } }
    // Positions come with the stops; the button appears once two of them are known.
    // Saved, so a recreation (rotation) with the map open shows it again; the effect below tells the view model either way.
    var showMap by rememberSaveable { mutableStateOf(false) }
    // While the map is open it is redrawn every second: the ages tick and the rider's bus moves on between reports.
    val tick by androidx.compose.runtime.produceState(nowLocal(), showMap) {
        while (showMap) {
            kotlinx.coroutines.delay(1000)
            value = nowLocal()
        }
    }
    // The lines and stops (cutting a long street way to the ride) only when the ride itself changes, off the main
    // thread; each second only the vehicles are worked out. Null only until the first is ready (no Map button yet).
    val geometry by androidx.compose.runtime.produceState<RideGeometry?>(null, d.geometryKey()) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { rideGeometry(d) }
    }
    // While a new geometry is worked out for changed legs, the last map stays: never null meanwhile (which would close
    // and reopen the map), and the old lines never place the vehicles of the new legs.
    val last = remember { LastMap() }
    val map = remember(geometry, d, tick) {
        val g = geometry
        when {
            g == null -> null
            g.fits(d) -> rideMap(g, d, tick).also { last.map = it }
            else -> last.map
        }
    }
    val dialogShown = showMap && map != null
    // The one place the view model hears of the map: polling at the map's rate runs exactly while the dialog is in the
    // composition (not merely wanted, with no map to show), so leaving it any way (back, sheet closed, activity recreated) ends it.
    val mapOpened by rememberUpdatedState(onMapOpened)
    val mapClosed by rememberUpdatedState(onMapClosed)
    DisposableEffect(dialogShown) {
        if (dialogShown) mapOpened()
        onDispose { if (dialogShown) mapClosed() }
    }
    if (dialogShown && map != null) {
        RideMapDialog(
            d, map, stringResource(R.string.map), { showMap = false },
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
      Box {
        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
            // The header with its actions: line and destination of a departure, or the connection's summary.
            item(key = "header") {
                val summary = rideSummary(d)
                val actions: @Composable () -> Unit = {
                    HeaderActions(
                        hasMap = map != null,
                        onMap = { showMap = true },
                        reminder = reminder,
                        reminderSet = reminder != null && reminder.key in activeReminders,
                        onReminder = { reminder?.let(toggle) },
                        // The ride as an image, with its text as the caption.
                        onShare = { share(rideCard(d, live, notices, nowLocal(), shareWords), shareText(d, words)) },
                        onCalendar = calendarEvent(d, words)?.let { e ->
                            { if (!addToCalendar(context, e)) Toast.makeText(context, noCalendar, Toast.LENGTH_SHORT).show() }
                        },
                        destination = destinationReminder,
                        destinationSet = destinationReminder != null && destinationReminder.key in activeReminders,
                        onDestination = { destinationReminder?.let(toggle) },
                    )
                }
                if (summary != null) {
                    SummaryHeader(summary, live, actions)
                } else {
                    (d.legs.firstOrNull()?.first ?: d.title)?.let { DepartureHeader(it, actions) { strikeNotices(it) } }
                }
            }
            d.walk?.let { w ->
                // The walk row's details: its distance, and that an estimate is only the straight line.
                item(key = "walk-note") {
                    val distance = formatDistance(w.meters, stringResource(R.string.decimal_separator))
                    Text(
                        if (w.estimated) distance + " · " + stringResource(R.string.walk_approximate) else distance,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                    )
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
                // The walk row's details show its distance in the note above (with "approximate" when estimated).
                if (d.departure == null || li > 0) item(key = "h$li") { LegHeader(if (d.walk != null) leg.copy(meters = null) else leg) { strikeNotices(leg) } }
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
                        if (!stopped && i == vehicleAt) VehicleBetween(leg.mode, color, first = i == 0, hollow = vehicle?.fromTimes == true)
                        Box {
                            StopRow(
                                st, leg.mode, first = i == 0, last = i == shown.lastIndex, color = color, live = legLive,
                                vehicleMode = leg.mode.takeIf { stopped && i == vehicleAt },
                                vehicleHollow = vehicle?.fromTimes == true,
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
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
      }
    }
}

/**
 * The actions of the sheet's header, right-aligned: the map (when there is one), the reminder bell (outlined when off,
 * filled and tinted when set) and ⋮ with Share, Add to calendar and the get-off alert for where a connection ends.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HeaderActions(
    hasMap: Boolean,
    onMap: () -> Unit,
    reminder: Reminder?,
    reminderSet: Boolean,
    onReminder: () -> Unit,
    onShare: () -> Unit,
    onCalendar: (() -> Unit)?,
    destination: Reminder?,
    destinationSet: Boolean,
    onDestination: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (hasMap) {
            Tip(stringResource(R.string.map)) {
                IconButton(onClick = onMap) { Icon(AppIcons.Map, stringResource(R.string.map)) }
            }
        }
        if (reminder != null) {
            val label = if (reminderSet) stringResource(R.string.reminder_set) else stringResource(R.string.remind_me, reminder.leadMinutes)
            Tip(label) {
                IconButton(onClick = onReminder) {
                    if (reminderSet) {
                        Icon(Icons.Filled.Notifications, label, tint = MaterialTheme.colorScheme.primary)
                    } else {
                        Icon(Icons.Outlined.Notifications, label)
                    }
                }
            }
        }
        var menu by remember { mutableStateOf(false) }
        Box {
            val more = stringResource(R.string.more_options)
            Tip(more) {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, more) }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.share)) },
                    leadingIcon = { Icon(Icons.Default.Share, null) },
                    onClick = { menu = false; onShare() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.add_to_calendar)) },
                    leadingIcon = { Icon(Icons.Default.DateRange, null) },
                    enabled = onCalendar != null,
                    onClick = { menu = false; onCalendar?.invoke() },
                )
                if (destination != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(if (destinationSet) R.string.get_off_remove else R.string.get_off_alarm, destination.stationName)) },
                        leadingIcon = {
                            Icon(
                                if (destinationSet) Icons.Filled.Notifications else Icons.Outlined.Notifications, null,
                                tint = if (destinationSet) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                            )
                        },
                        onClick = { menu = false; onDestination() },
                    )
                }
            }
        }
    }
}

/** An icon button with its label as a tooltip on long press. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Tip(label: String, content: @Composable () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) { content() }
}

/** A departure's header: line, destination (up to two lines), strike, then the actions. */
@Composable
private fun DepartureHeader(leg: Leg, actions: @Composable () -> Unit, onStrike: () -> Unit) {
    // Actions at the top right, also when the destination takes two lines.
    Row(Modifier.padding(start = 24.dp, end = 8.dp, top = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.Top) {
        LineBadge(leg.line, leg.mode, Modifier.padding(top = 12.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(top = 10.dp)) {
            Text(
                leg.direction,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (leg.strike != null || leg.cancelled || leg.wheelchair == true || leg.bikes == true) {
                Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    leg.strike?.let { StrikeChip(it, onClick = onStrike) }
                    if (leg.cancelled) Text(stringResource(R.string.cancelled), color = StatusColors.late(), style = MaterialTheme.typography.labelLarge)
                    AccessMarks(leg.wheelchair, leg.bikes, size = 18.dp)
                }
            }
        }
        actions()
    }
}

/** A connection's header: "07:05 → 08:05", where from and to, duration and changes, then the actions. */
@Composable
private fun SummaryHeader(s: RideSummary, live: Boolean, actions: @Composable () -> Unit) {
    // Actions at the top right: from → to may take two lines.
    Row(Modifier.padding(start = 24.dp, end = 8.dp, top = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                s.departs?.let { TimeWithDelay(it, if (live) s.departsLive else null, cancelled = false, big = true) }
                Text(" → ", style = MaterialTheme.typography.titleLarge)
                s.arrives?.let { TimeWithDelay(it, if (live) s.arrivesLive else null, cancelled = false, big = true) }
            }
            // One line when it fits, else from and "→ to" on a line each (never broken inside a name).
            FromToText(s.from, s.to, MaterialTheme.typography.bodyMedium)
            val parts = listOfNotNull(
                s.duration?.let { durationText(it) },
                when {
                    s.walkOnly -> null
                    s.changes == 0 -> stringResource(R.string.direct)
                    else -> pluralStringResource(R.plurals.transfers, s.changes, s.changes)
                },
            )
            Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        actions()
    }
}

@Composable
private fun durationText(p: DurationParts): String =
    if (p.hours == 0L) stringResource(R.string.minutes_short, p.minutes.toInt())
    else stringResource(R.string.hours_minutes, p.hours.toInt(), p.minutes.toString().padStart(2, '0'))

@Composable
private fun LegHeader(leg: Leg, onStrike: () -> Unit) {
    Row(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (leg.mode == Mode.WALK) {
            Icon(AppIcons.Walk, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            // "Walk · 3 min · 174 m → Meran, Theaterplatz" (EFA's distance along the streets when it gives one).
            val mins = walkLegMinutes(leg)
            val distance = leg.meters?.let { formatDistance(it, stringResource(R.string.decimal_separator)) }
            val minutes = mins?.let { stringResource(R.string.minutes_short, it) }
            val desc = listOfNotNull(
                stringResource(R.string.walk),
                mins?.let { stringResource(R.string.walk_exact_desc, it) },
                distance,
                "→ " + leg.to.name,
            ).joinToString(", ")
            Text(
                listOfNotNull(stringResource(R.string.walk), minutes, distance).joinToString(" · ") + " →\u00A0" + leg.to.name,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { contentDescription = desc },
            )
        } else {
            LineBadge(leg.line, leg.mode)
            Spacer(Modifier.width(12.dp))
            Text(
                leg.direction,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (leg.wheelchair == true || leg.bikes == true) {
                Spacer(Modifier.width(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { AccessMarks(leg.wheelchair, leg.bikes, size = 18.dp) }
            }
            leg.strike?.let {
                Spacer(Modifier.width(8.dp))
                StrikeChip(it, onClick = onStrike)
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
    val text = when {
        // No GPS: placed by its live times, and said so.
        v.fromTimes -> line + " · " + stringResource(R.string.estimated_position)
        positionIsOld(v.state) -> line + " " + stringResource(R.string.position_time, v.state.at.hm())
        else -> line
    }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
    )
}

/** The vehicle on the line between the previous stop and the one it is heading to. */
@Composable
private fun VehicleBetween(mode: Mode, color: Color, first: Boolean, hollow: Boolean = false) {
    Row(Modifier.fillMaxWidth().height(28.dp).padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(48.dp))
        Box(Modifier.width(24.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val cx = size.width / 2
                drawLine(color, Offset(cx, if (first) size.height / 2 else 0f), Offset(cx, size.height), 4.dp.toPx())
            }
            VehicleMark(mode, color, hollow)
        }
    }
}

/** The vehicle on the stop list; [hollow]: its place is estimated from live times (no GPS), as on the map. */
@Composable
private fun VehicleMark(mode: Mode, color: Color, hollow: Boolean = false) {
    if (hollow) {
        val label = stringResource(R.string.estimated_position)
        Box(
            Modifier.size(22.dp).clip(CircleShape).background(Color.White).border(2.dp, color, CircleShape)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Icon(mode.icon(), null, tint = color, modifier = Modifier.size(14.dp))
        }
        return
    }
    Box(Modifier.size(22.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
        Icon(mode.icon(), null, tint = Color.White, modifier = Modifier.size(14.dp))
    }
}

@Composable
private fun StopRow(
    st: StopTime, mode: Mode, first: Boolean, last: Boolean, color: Color, live: Boolean, vehicleMode: Mode? = null, alarm: Boolean = false,
    vehicleHollow: Boolean = false,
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
            if (vehicleMode != null) VehicleMark(vehicleMode, color, vehicleHollow)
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

/** The map last worked out with a geometry that fit the details (see [DetailsSheet]). */
private class LastMap {
    var map: RideMap? = null
}
