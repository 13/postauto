package app.postauto.ui

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.postauto.PostautoApp
import app.postauto.R
import app.postauto.core.Log
import app.postauto.core.OfflineMapArea
import app.postauto.core.OfflineMapError
import app.postauto.core.offlineMapSpaceNeeded
import app.postauto.core.OfflineMapPhase
import app.postauto.core.OfflineMapProgress
import app.postauto.core.OfflineMapRun
import app.postauto.core.OfflineMapState
import app.postauto.core.megabytes
import app.postauto.map.OfflineMapWorker
import app.postauto.map.OfflineMaps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * "Offline map" in Settings → Data: download, pause, resume, update or delete the map of South Tyrol the ride map
 * uses without network. The download itself runs in [OfflineMapWorker]; its WorkManager job decides whether it is
 * running or waiting, [OfflineMaps] what is downloaded.
 */
@Composable
internal fun OfflineMapCard() {
    val context = LocalContext.current
    val app = context.applicationContext
    val stored by OfflineMaps.state.collectAsStateWithLifecycle()
    val job by remember(app) { OfflineMapWorker.jobs(app) }.collectAsStateWithLifecycle(null)
    LaunchedEffect(Unit) {
        try {
            OfflineMaps.load(app)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("offlinemap", "cannot read regions: ${e.message}")
        }
    }
    val state = stored.copy(
        run = job?.let { (running, wifi) ->
            when {
                running -> OfflineMapRun.RUNNING
                wifi -> OfflineMapRun.WAITING_WIFI
                else -> OfflineMapRun.WAITING_NETWORK
            }
        } ?: OfflineMapRun.IDLE,
    )
    var askDownload by rememberSaveable { mutableStateOf(false) }
    var askDelete by rememberSaveable { mutableStateOf(false) }
    val estimate = megabytes(OfflineMapArea.estimatedBytes)

    Text(stringResource(R.string.offline_map), style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(4.dp))
    val ready = state.ready
    if (ready == null) {
        Text(stringResource(R.string.offline_map_body, estimate), style = MaterialTheme.typography.bodyMedium)
    } else {
        KeyValue(stringResource(R.string.offline_map_downloaded_label), mediumDate(ready.downloadedAt))
        KeyValue(stringResource(R.string.size_label), stringResource(R.string.offline_map_megabytes, megabytes(ready.sizeBytes)))
    }
    when (state.phase) {
        OfflineMapPhase.DOWNLOADING, OfflineMapPhase.WAITING, OfflineMapPhase.PAUSED -> {
            Spacer(Modifier.height(8.dp))
            Text(progressText(state), style = MaterialTheme.typography.bodySmall)
            val fraction = state.pending?.fraction
            when {
                state.phase == OfflineMapPhase.DOWNLOADING && fraction == null ->
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                fraction != null -> LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            }
        }
        else -> {}
    }
    state.error?.let {
        Spacer(Modifier.height(8.dp))
        Text(errorText(it, state, retrying = state.run != OfflineMapRun.IDLE), color = StatusColors.late(), style = MaterialTheme.typography.bodySmall)
    }
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when (state.phase) {
            OfflineMapPhase.NOT_DOWNLOADED -> FilledTonalButton(onClick = { askDownload = true }) { Text(stringResource(R.string.offline_map_download)) }
            OfflineMapPhase.DOWNLOADING, OfflineMapPhase.WAITING -> {
                FilledTonalButton(onClick = { OfflineMapWorker.stop(app) }) { Text(stringResource(R.string.offline_map_pause)) }
                OutlinedButton(onClick = {
                    OfflineMapWorker.stop(app)
                    runInAppScope(app, "cancel") { OfflineMaps.cancelPending(app) }
                }) { Text(stringResource(R.string.cancel)) }
            }
            OfflineMapPhase.PAUSED -> {
                FilledTonalButton(onClick = { askDownload = true }) { Text(stringResource(R.string.offline_map_resume)) }
                OutlinedButton(onClick = { askDelete = true }) { Text(stringResource(R.string.offline_map_delete)) }
            }
            OfflineMapPhase.READY -> {
                FilledTonalButton(onClick = { askDownload = true }) { Text(stringResource(R.string.offline_map_update)) }
                OutlinedButton(onClick = { askDelete = true }) { Text(stringResource(R.string.offline_map_delete)) }
            }
        }
    }
    if (askDownload) {
        DownloadDialog(
            estimate = estimate,
            update = ready != null,
            metered = isMetered(context),
            onDismiss = { askDownload = false },
            onConfirm = { wifiOnly ->
                askDownload = false
                OfflineMapWorker.start(app, wifiOnly)
            },
        )
    }
    if (askDelete) {
        AlertDialog(
            onDismissRequest = { askDelete = false },
            title = { Text(stringResource(R.string.offline_map_delete_title)) },
            text = { Text(stringResource(R.string.offline_map_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    askDelete = false
                    OfflineMapWorker.stop(app)
                    runInAppScope(app, "delete") { OfflineMaps.delete(app) }
                }) { Text(stringResource(R.string.offline_map_delete)) }
            },
            dismissButton = { TextButton(onClick = { askDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/**
 * Runs a delete or cancel in the application scope, so leaving Settings does not abort it half way (a composition
 * scope ends with the screen). Any other failure shows as the card's "other" error instead of crashing the app.
 */
private fun runInAppScope(app: Context, what: String, block: suspend () -> Unit) {
    (app as PostautoApp).appScope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("offlinemap", "$what failed: ${e::class.simpleName}: ${e.message}")
            OfflineMaps.failed(OfflineMapError.OTHER)
        }
    }
}

/** Size and Wi-Fi-only choice before a download; on mobile data it says so. */
@Composable
private fun DownloadDialog(estimate: Long, update: Boolean, metered: Boolean, onDismiss: () -> Unit, onConfirm: (Boolean) -> Unit) {
    var wifiOnly by rememberSaveable { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (update) R.string.offline_map_update_title else R.string.offline_map_download_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.offline_map_download_body, estimate))
                if (metered) {
                    Text(
                        stringResource(if (wifiOnly) R.string.offline_map_metered_wait else R.string.offline_map_metered_now, estimate),
                        color = StatusColors.late(),
                    )
                }
                Row(
                    Modifier.fillMaxWidth().toggleable(wifiOnly, role = Role.Checkbox) { wifiOnly = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = wifiOnly, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.offline_map_wifi_only), style = MaterialTheme.typography.bodyLarge)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(wifiOnly) }) {
                Text(stringResource(if (update) R.string.offline_map_update else R.string.offline_map_download))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun progressText(s: OfflineMapState): String {
    val p: OfflineMapProgress? = s.pending
    val amount = p?.let { q ->
        (q.percent?.let { "$it % · " } ?: "") + stringResource(R.string.offline_map_megabytes, megabytes(q.bytes))
    }
    val what = when (s.phase) {
        OfflineMapPhase.DOWNLOADING -> stringResource(if (s.ready != null) R.string.offline_map_updating else R.string.offline_map_downloading)
        OfflineMapPhase.WAITING -> stringResource(if (s.run == OfflineMapRun.WAITING_WIFI) R.string.offline_map_waiting_wifi else R.string.offline_map_waiting_network)
        else -> stringResource(R.string.offline_map_paused)
    }
    return if (amount != null && p != null && (p.completed > 0 || s.phase == OfflineMapPhase.DOWNLOADING)) "$what · $amount" else what
}

@Composable
private fun errorText(e: OfflineMapError, state: OfflineMapState, retrying: Boolean): String {
    val needed = state.neededBytes ?: offlineMapSpaceNeeded(OfflineMapArea.estimatedBytes, state.ready != null)
    val reason = if (e == OfflineMapError.STORAGE) {
        stringResource(R.string.offline_map_error_storage, megabytes(needed))
    } else stringResource(
        when (e) {
            OfflineMapError.CONNECTION -> R.string.offline_map_error_connection
            OfflineMapError.SERVER -> R.string.offline_map_error_server
            OfflineMapError.STORAGE -> R.string.offline_map_error_storage // handled above
            OfflineMapError.OTHER -> R.string.offline_map_error_other
        },
    )
    return if (retrying) stringResource(R.string.offline_map_error_retrying, reason) else reason
}

private fun mediumDate(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

private fun isMetered(context: Context): Boolean =
    context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true
