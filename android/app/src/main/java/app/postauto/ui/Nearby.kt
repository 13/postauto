package app.postauto.ui

import app.postauto.presentation.*
import app.postauto.R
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
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.postauto.core.Station

/**
 * "Locate me": locates, asks for location permission, or — once Android no longer shows its prompt — opens the app's
 * system settings, where location can be allowed. [pickFor] = use the nearest stop directly. Null where the platform
 * cannot locate (the UI then hides the feature).
 */
@Composable
fun rememberLocationAction(vm: MainViewModel, pickFor: PickTarget?): (() -> Unit)? = rememberLocationAction(
    locate = { vm.locateWith(it, pickFor) },
    denied = vm::locationDenied,
    refusedBefore = { vm.nearby.value == NearbyState.Failed(NearbyState.Reason.DENIED) },
)

/** "Current location" in the picker for [target]: the same permission steps, then the position itself is picked. */
@Composable
fun rememberHereAction(vm: MainViewModel, target: PickTarget): (() -> Unit)? {
    val name = stringResource(R.string.current_location)
    return rememberLocationAction(
        locate = { locator -> vm.pickHereWith(target, name) { locator.current()?.let { it.lat to it.lon } } },
        denied = vm::hereDenied,
        refusedBefore = { vm.here.value == HereState.DENIED },
    )
}

@Composable
private fun rememberLocationAction(locate: (Locator) -> Unit, denied: () -> Unit, refusedBefore: () -> Boolean): (() -> Unit)? {
    val locator = rememberLocator() ?: return null
    val context = LocalContext.current
    val ask = rememberLocationPermission { granted ->
        if (granted) locate(locator) else denied()
    }
    return {
        val rationale = context.findActivity()?.let { a ->
            AndroidLocator.PERMISSIONS.any { ActivityCompat.shouldShowRequestPermissionRationale(a, it) }
        } ?: false
        when (locationStep(locator.hasPermission(), canAsk = !refusedBefore() || rationale)) {
            LocationStep.LOCATE -> locate(locator)
            LocationStep.ASK -> ask()
            LocationStep.OPEN_SETTINGS -> context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** One position from [locator], handed to the view model (which keeps the lookup alive if the screen closes). */
fun MainViewModel.locateWith(locator: Locator, pickFor: PickTarget?) =
    locateWith(pickFor) { locator.current()?.let { it.lat to it.lon } }

@Composable
fun nearbyProblemText(reason: NearbyState.Reason): String = stringResource(
    when (reason) {
        NearbyState.Reason.NO_LOCATION -> R.string.nearby_no_location
        NearbyState.Reason.NO_TIMETABLE -> R.string.nearby_no_timetable
        NearbyState.Reason.NONE_CLOSE -> R.string.nearby_none
        NearbyState.Reason.DENIED -> R.string.nearby_denied
    },
)

/** "Nearby" section of the stop picker: [stops] once found (see [pickerSuggestions]), else the state's action. */
fun LazyListScope.nearbyItems(
    state: NearbyState,
    stops: List<NearbyStop>?,
    onLocate: (() -> Unit)?,
    alertOf: @Composable (Station) -> String? = { null },
    onPick: (Station) -> Unit,
) {
    if (onLocate == null) return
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
        is NearbyState.Found -> items(stops.orEmpty(), key = { "n" + it.station.id }) { n ->
            // "~4 min walk · 300 m": the walk is an offline estimate, the distance as the crow flies.
            val distance = formatDistance(n.meters, stringResource(R.string.decimal_separator))
            StationRow(
                n.station, Icons.Default.Place,
                detail = stringResource(R.string.walk_approx, n.walkMinutes) + " · " + distance,
                detailDescription = stringResource(R.string.walk_approx_desc, n.walkMinutes) + ", " + distance,
                alert = alertOf(n.station),
            ) { onPick(n.station) }
        }
    }
}

/** "Current location" at the top of the stop picker; its state shows locating or why it failed. */
fun LazyListScope.hereItem(state: HereState, onClick: (() -> Unit)?) {
    if (onClick == null) return
    item(key = "here") {
        when (state) {
            HereState.LOCATING -> ActionRow(stringResource(R.string.nearby_locating), busy = true, icon = AppIcons.MyLocation)
            HereState.NO_LOCATION -> ActionRow(nearbyProblemText(NearbyState.Reason.NO_LOCATION), onClick = onClick, icon = AppIcons.MyLocation)
            HereState.DENIED -> ActionRow(nearbyProblemText(NearbyState.Reason.DENIED), onClick = onClick, icon = AppIcons.MyLocation)
            HereState.IDLE -> ActionRow(stringResource(R.string.current_location), onClick = onClick, icon = AppIcons.MyLocation)
        }
    }
}

@Composable
private fun ActionRow(text: String, busy: Boolean = false, onClick: (() -> Unit)? = null, icon: ImageVector = Icons.Default.Place) {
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
                Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            }
        }
        Spacer(Modifier.width(16.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
    }
}
