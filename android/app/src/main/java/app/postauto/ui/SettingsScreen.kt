package app.postauto.ui

import app.postauto.presentation.*
import app.postauto.R
import app.postauto.core.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.postauto.data.TimetableStore

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel) {
    val status by vm.dataStatus.collectAsStateWithLifecycle()
    val progress by vm.dataProgress.collectAsStateWithLifecycle()
    val error by vm.dataError.collectAsStateWithLifecycle()
    val interrupted by vm.dataInterrupted.collectAsStateWithLifecycle()
    val wifiOnly by vm.wifiOnly.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Card {
                Text(stringResource(R.string.offline_timetable), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                when (val s = status) {
                    is TimetableStore.Status.Missing -> Text(stringResource(R.string.offline_not_downloaded), style = MaterialTheme.typography.bodyMedium)
                    is TimetableStore.Status.Ready -> {
                        s.validTo?.let { KeyValue(stringResource(R.string.valid_until_label), it.mediumDate()) }
                        s.importedAt?.let { KeyValue(stringResource(R.string.updated_label), it.mediumDateShortTime()) }
                        KeyValue(stringResource(R.string.size_label), "${s.sizeBytes / 1_000_000} MB")
                    }
                }
                progress?.let { p ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(if (p.phase == TimetableStore.Phase.DOWNLOADING) R.string.offline_downloading else R.string.offline_importing) +
                            (p.fraction?.let { " ${(it * 100).toInt()} %" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val fraction = p.fraction
                    if (fraction != null) {
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                }
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.update_failed, it), color = StatusColors.late(), style = MaterialTheme.typography.bodySmall)
                }
                if (interrupted && error == null) {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.update_interrupted), color = StatusColors.late(), style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(12.dp))
                FilledTonalButton(onClick = vm::downloadTimetable, enabled = progress == null) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.update_now))
                }
                if (vm.scheduledUpdates) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.wifi_only), style = MaterialTheme.typography.bodyLarge)
                            Text(stringResource(R.string.wifi_only_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = wifiOnly, onCheckedChange = vm::setWifiOnly)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Card {
                Text(stringResource(R.string.about), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.about_body), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(16.dp)) { content() }
    }
}

@Composable
private fun KeyValue(k: String, v: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(k, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(v, style = MaterialTheme.typography.bodyMedium)
    }
}
