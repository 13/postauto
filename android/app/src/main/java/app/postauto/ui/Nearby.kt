package app.postauto.ui

import app.postauto.core.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.postauto.R
import app.postauto.core.Station
import app.postauto.data.Locator
import java.util.Locale

/** Returns an action that asks for location permission if needed and then runs [onGranted]. */
@Composable
fun rememberLocationAction(onGranted: () -> Unit, onDenied: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val granted by rememberUpdatedState(onGranted)
    val denied by rememberUpdatedState(onDenied)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.any { it }) granted() else denied()
    }
    return { if (Locator.hasPermission(context)) granted() else launcher.launch(Locator.PERMISSIONS) }
}

fun formatDistance(m: Int): String =
    if (m < 1000) "$m m" else String.format(Locale.getDefault(), "%.1f km", m / 1000.0)

@Composable
fun nearbyProblemText(reason: NearbyState.Reason): String = stringResource(
    when (reason) {
        NearbyState.Reason.NO_LOCATION -> R.string.nearby_no_location
        NearbyState.Reason.NO_TIMETABLE -> R.string.nearby_no_timetable
        NearbyState.Reason.NONE_CLOSE -> R.string.nearby_none
        NearbyState.Reason.DENIED -> R.string.nearby_denied
    },
)

/** "Nearby" section of the stop picker. */
fun LazyListScope.nearbyItems(state: NearbyState, onLocate: () -> Unit, onPick: (Station) -> Unit) {
    item {
        Text(
            stringResource(R.string.nearby),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
        )
    }
    when (state) {
        NearbyState.Idle -> item { ActionRow(stringResource(R.string.nearby_show), onClick = onLocate) }
        NearbyState.Locating -> item { ActionRow(stringResource(R.string.nearby_locating), busy = true) }
        is NearbyState.Failed -> item { ActionRow(nearbyProblemText(state.reason), onClick = onLocate) }
        is NearbyState.Found -> items(state.stops.take(5), key = { "n" + it.first.id }) { (st, m) ->
            StationRow(st, Icons.Default.Place, trailing = formatDistance(m)) { onPick(st) }
        }
    }
}

@Composable
private fun ActionRow(text: String, busy: Boolean = false, onClick: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Default.Place, null, tint = MaterialTheme.colorScheme.primary)
            }
        }
        Spacer(Modifier.width(16.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
    }
}
