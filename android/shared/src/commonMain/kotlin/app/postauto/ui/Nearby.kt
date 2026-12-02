package app.postauto.ui

import app.postauto.presentation.*
import app.postauto.resources.*
import app.postauto.core.*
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
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.unit.dp
import app.postauto.core.Station

/**
 * "Locate me": asks for location permission if needed, then gets a position and hands it to the view model
 * ([pickFor] = use the nearest stop directly). Null where the platform cannot locate (the UI hides the feature).
 */
@Composable
fun rememberLocationAction(vm: MainViewModel, pickFor: PickTarget?): (() -> Unit)? {
    val locator = rememberLocator() ?: return null
    val scope = rememberCoroutineScope()
    val ask = rememberLocationPermission { granted ->
        if (granted) scope.locateWith(vm, locator, pickFor) else vm.locationDenied()
    }
    return ask
}

/** Gets one position from [locator] and passes it to [vm] (ignored while a lookup is running). */
fun CoroutineScope.locateWith(vm: MainViewModel, locator: Locator, pickFor: PickTarget?) {
    if (!vm.locationRequested()) return
    launch {
        val p = locator.current()
        if (p == null) vm.locationUnavailable() else vm.locate(p.lat, p.lon, pickFor)
    }
}

@Composable
fun nearbyProblemText(reason: NearbyState.Reason): String = stringResource(
    when (reason) {
        NearbyState.Reason.NO_LOCATION -> Res.string.nearby_no_location
        NearbyState.Reason.NO_TIMETABLE -> Res.string.nearby_no_timetable
        NearbyState.Reason.NONE_CLOSE -> Res.string.nearby_none
        NearbyState.Reason.DENIED -> Res.string.nearby_denied
    },
)

/** "Nearby" section of the stop picker. */
fun LazyListScope.nearbyItems(state: NearbyState, onLocate: (() -> Unit)?, onPick: (Station) -> Unit) {
    if (onLocate == null) return
    item {
        Text(
            stringResource(Res.string.nearby),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
        )
    }
    when (state) {
        NearbyState.Idle -> item { ActionRow(stringResource(Res.string.nearby_show), onClick = onLocate) }
        NearbyState.Locating -> item { ActionRow(stringResource(Res.string.nearby_locating), busy = true) }
        is NearbyState.Failed -> item { ActionRow(nearbyProblemText(state.reason), onClick = onLocate) }
        is NearbyState.Found -> items(state.stops.take(5), key = { "n" + it.first.id }) { (st, m) ->
            StationRow(st, Icons.Default.Place, trailing = formatDistance(m, stringResource(Res.string.decimal_separator))) { onPick(st) }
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
