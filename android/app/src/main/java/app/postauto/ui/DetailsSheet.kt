package app.postauto.ui

import app.postauto.data.Reminder
import androidx.core.content.ContextCompat
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.Icons
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.os.Build
import android.content.pm.PackageManager
import android.Manifest
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.postauto.R
import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.StopTime
import java.time.Duration
import java.time.LocalDateTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailsSheet(
    d: Details,
    now: LocalDateTime,
    live: Boolean,
    onDismiss: () -> Unit,
    reminder: Reminder? = null,
    reminderActive: Boolean = false,
    onToggleReminder: (Reminder) -> Unit = {},
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
            if (reminder != null) {
                item(key = "reminder") { ReminderButton(reminder, reminderActive, onToggleReminder) }
            }
            val legs = if (d.legs.isEmpty()) listOfNotNull(d.title?.let { it to emptyList<StopTime>() }) else d.legs
            legs.forEachIndexed { li, (leg, stops) ->
                if (li > 0) {
                    val prev = legs[li - 1].first
                    val wait = prev.to.planned?.let { a -> leg.from.planned?.let { Duration.between(a, it) } }
                    if (leg.mode != Mode.WALK && prev.mode != Mode.WALK) {
                        item(key = "t$li") {
                            Text(
                                stringResource(R.string.transfer) + (wait?.let { " · " + it.toMinutes() + " min" } ?: ""),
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
                itemsIndexed(shown, key = { i, _ -> "s$li-$i" }) { i, st ->
                    StopRow(st, first = i == 0, last = i == shown.lastIndex, color = color, live = live)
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
private fun ReminderButton(r: Reminder, active: Boolean, onToggle: (Reminder) -> Unit) {
    var denied by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        if (granted) onToggle(r)
    }
    val context = LocalContext.current
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        val click = {
            val needsAsk = !active && Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (needsAsk) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else onToggle(r)
        }
        if (active) {
            FilledTonalButton(onClick = click, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Notifications, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.reminder_set))
            }
        } else {
            OutlinedButton(onClick = click, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Notifications, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.remind_me, r.leadMinutes))
            }
        }
        if (denied) {
            Text(
                stringResource(R.string.reminder_no_permission),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun LegHeader(leg: Leg) {
    Row(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (leg.mode == Mode.WALK) {
            Icon(AppIcons.Walk, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            val mins = leg.from.planned?.let { a -> leg.to.planned?.let { Duration.between(a, it).toMinutes() } }
            Text(
                stringResource(R.string.walk) + (mins?.let { " · $it min" } ?: "") + " → " + leg.to.name,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LineBadge(leg.line, leg.mode)
            Spacer(Modifier.width(12.dp))
            Text(leg.direction, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (leg.cancelled) {
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.cancelled), color = StatusColors.late(), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun StopRow(st: StopTime, first: Boolean, last: Boolean, color: Color, live: Boolean) {
    val planned = (if (last) st.arrPlanned ?: st.depPlanned else st.depPlanned ?: st.arrPlanned)
    val est = if (last) st.arrEstimated ?: st.depEstimated else st.depEstimated ?: st.arrEstimated
    val endpoint = first || last
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(48.dp)) {
            if (planned != null) TimeWithDelay(planned, if (live) est else null, cancelled = false, big = false)
        }
        Canvas(Modifier.width(24.dp).fillMaxHeight().padding(vertical = 0.dp)) {
            val cx = size.width / 2
            val cy = size.height / 2
            val stroke = 4.dp.toPx()
            if (!first) drawLine(color, Offset(cx, 0f), Offset(cx, cy), stroke)
            if (!last) drawLine(color, Offset(cx, cy), Offset(cx, size.height), stroke)
            val r = if (endpoint) 7.dp.toPx() else 4.5.dp.toPx()
            drawCircle(color, r, Offset(cx, cy))
            if (endpoint) drawCircle(Color.White, r - 3.dp.toPx(), Offset(cx, cy))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(vertical = if (endpoint) 10.dp else 6.dp), verticalArrangement = Arrangement.Center) {
            Text(
                st.name,
                style = if (endpoint) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                fontWeight = if (endpoint) FontWeight.SemiBold else FontWeight.Normal,
            )
            st.platform?.takeIf { endpoint }?.let {
                Text(stringResource(R.string.platform, it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
