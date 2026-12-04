package app.postauto.ui

import androidx.compose.ui.platform.LocalLocale
import app.postauto.presentation.*
import app.postauto.R
import app.postauto.core.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.postauto.core.Station
import kotlinx.coroutines.delay

@Composable
fun StationPickerScreen(vm: MainViewModel, target: PickTarget) {
    var q by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<Station>()) }
    var places by remember { mutableStateOf(emptyList<Station>()) }
    val here by vm.here.collectAsStateWithLifecycle()
    val hereAction = rememberHereAction(vm, target)
    val favorites by vm.favorites.collectAsStateWithLifecycle()
    val recents by vm.recents.collectAsStateWithLifecycle()
    val nearby by vm.nearby.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    val locator = rememberLocator()
    val locate = rememberLocationAction(vm, null)

    LaunchedEffect(Unit) {
        focus.requestFocus()
        // Permission already given earlier: show nearby stops right away (last known position is instant). Only
        // for From: the destination picker shows no nearby stops.
        if (target == PickTarget.FROM && locator?.hasPermission() == true) vm.locateWith(locator, null)
    }
    LaunchedEffect(q) {
        if (q.isBlank()) {
            results = emptyList()
        } else {
            delay(100)
            results = vm.search(q)
        }
    }
    // Addresses and places (EFA, online): their own, slower request. A new query cancels the old one with this effect.
    LaunchedEffect(q) {
        if (q.isBlank()) {
            places = emptyList()
        } else {
            delay(350)
            places = vm.searchPlaces(q)
        }
    }

    Scaffold(
        topBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
                    TextField(
                        value = q,
                        onValueChange = { q = it },
                        placeholder = {
                            Text(stringResource(if (target == PickTarget.FROM) R.string.search_from else R.string.search_to))
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {
                            val st = vm.state.value
                            (withoutOtherField(results, target, st.from, st.to).firstOrNull() ?: withoutOtherField(places, target, st.from, st.to).firstOrNull())?.let { vm.pick(target, it) }
                        }),
                        trailingIcon = {
                            if (q.isNotEmpty()) IconButton(onClick = { q = "" }) { Icon(Icons.Default.Clear, stringResource(R.string.clear)) }
                        },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier.weight(1f).focusRequester(focus),
                    )
                }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize().imePadding()) {
            if (q.isBlank()) {
                // Nothing that the other field holds; for To no "Current location" and no nearby stops.
                val sug = pickerSuggestions(target, state.from, state.to, favorites, recents, nearby)
                if (sug.here) hereItem(here, hereAction)
                if (sug.nearby) nearbyItems(nearby, sug.nearbyStops, locate, alertOf = { pickerAlert(vm, it) }) { vm.pick(target, it) }
                if (sug.favorites.isNotEmpty()) {
                    item { SectionTitle(stringResource(R.string.favorites)) }
                    items(sug.favorites, key = { "f" + it.id }) { StationRow(it, Icons.Default.Star, alert = pickerAlert(vm, it)) { vm.pick(target, it) } }
                }
                if (sug.recents.isNotEmpty()) {
                    item { SectionTitle(stringResource(R.string.recent)) }
                    items(sug.recents, key = { "r" + it.id }) { StationRow(it, if (it.isPlace) placeIcon(it) else AppIcons.History, alert = pickerAlert(vm, it)) { vm.pick(target, it) } }
                }
                if (sug.favorites.isEmpty() && sug.recents.isEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.search_hint),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(24.dp),
                        )
                    }
                }
            } else {
                val shownResults = withoutOtherField(results, target, state.from, state.to)
                val shownPlaces = withoutOtherField(places, target, state.from, state.to)
                items(shownResults, key = { it.id }) { StationRow(it, Icons.Default.Place, alert = pickerAlert(vm, it)) { vm.pick(target, it) } }
                if (shownPlaces.isNotEmpty()) {
                    item { SectionTitle(stringResource(R.string.places_section)) }
                    items(shownPlaces, key = { "p" + it.id }) { StationRow(it, placeIcon(it)) { vm.pick(target, it) } }
                }
                if (shownResults.isEmpty() && shownPlaces.isEmpty()) {
                    item {
                        Text(stringResource(R.string.no_stop_found), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
                    }
                }
            }
        }
    }
}

/** Icon of an address or POI row (stops use their section's icon). */
fun placeIcon(station: Station): ImageVector = when (station.kind) {
    PlaceKind.POI -> AppIcons.Flag
    PlaceKind.LOCATION -> AppIcons.MyLocation
    else -> Icons.Default.Home
}

/** "⚠ <title>" (+ " · until <date>") for a stop-level service alert, in the app's language. */
@Composable
private fun pickerAlert(vm: MainViewModel, station: Station): String? {
    if (station.isPlace) return null
    val now by vm.now.collectAsStateWithLifecycle()
    val language = LocalLocale.current.platformLocale.language
    val alert = vm.stationAlert(station.id) ?: return null
    val until = alertUntil(alert, now)?.shortDate()?.let { " · " + stringResource(R.string.alert_until, it) }.orEmpty()
    return "⚠ " + alert.title(language) + until
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
fun StationRow(
    station: Station,
    icon: ImageVector,
    trailing: String? = null,
    alert: String? = null,
    /** A quiet line under the name (the estimated walk of a nearby stop). */
    detail: String? = null,
    detailDescription: String? = null,
    onClick: () -> Unit,
) {
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(station.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (station.altName.isNotBlank() && station.altName != station.name) {
                    Text(
                        station.altName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (detail != null) {
                    Text(
                        detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (detailDescription != null) Modifier.semantics { contentDescription = detailDescription } else Modifier,
                    )
                }
                if (alert != null) {
                    Text(
                        alert,
                        style = MaterialTheme.typography.bodySmall,
                        color = StatusColors.late(),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                Text(trailing, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    }
}
