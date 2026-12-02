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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.postauto.core.Station

/**
 * "Locate me": locates, asks for location permission, or — once Android no longer shows its prompt — opens the app's
 * system settings, where location can be allowed. [pickFor] = use the nearest stop directly. Null where the platform
 * cannot locate (the UI then hides the feature).
 */
@Composable
fun rememberLocationAction(vm: MainViewModel, pickFor: PickTarget?): (() -> Unit)? {
    val locator = rememberLocator() ?: return null
    val context = LocalContext.current
    val ask = rememberLocationPermission { granted ->
        if (granted) vm.locateWith(locator, pickFor) else vm.locationDenied()
    }
    return {
        val refusedBefore = vm.nearby.value == NearbyState.Failed(NearbyState.Reason.DENIED)
        val rationale = context.findActivity()?.let { a ->
            AndroidLocator.PERMISSIONS.any { ActivityCompat.shouldShowRequestPermissionRationale(a, it) }
        } ?: false
        when (locationStep(locator.hasPermission(), canAsk = !refusedBefore || rationale)) {
            LocationStep.LOCATE -> vm.locateWith(locator, pickFor)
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

/** "Nearby" section of the stop picker. */
fun LazyListScope.nearbyItems(
    state: NearbyState,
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
        is NearbyState.Found -> items(state.stops.take(5), key = { "n" + it.first.id }) { (st, m) ->
            StationRow(st, Icons.Default.Place, trailing = formatDistance(m, stringResource(R.string.decimal_separator)), alert = alertOf(st)) { onPick(st) }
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
