package app.postauto.ui

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.postauto.BuildConfig
import app.postauto.R
import app.postauto.data.Prefs
import app.postauto.data.StopNames
import app.postauto.data.ThemeMode
import app.postauto.data.TimetableStore
import app.postauto.presentation.MainViewModel
import app.postauto.presentation.Screen
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel) {
    val status by vm.dataStatus.collectAsStateWithLifecycle()
    val progress by vm.dataProgress.collectAsStateWithLifecycle()
    val error by vm.dataError.collectAsStateWithLifecycle()
    val interrupted by vm.dataInterrupted.collectAsStateWithLifecycle()
    val wifiOnly by vm.wifiOnly.collectAsStateWithLifecycle()
    val theme by vm.theme.collectAsStateWithLifecycle()
    val dynamicColor by vm.dynamicColor.collectAsStateWithLifecycle()
    val stopNames by vm.stopNames.collectAsStateWithLifecycle()
    val reminderLead by vm.reminderLead.collectAsStateWithLifecycle()
    val recents by vm.recents.collectAsStateWithLifecycle()
    val disruptionAlerts by vm.disruptionAlerts.collectAsStateWithLifecycle()
    var notificationsDenied by remember { mutableStateOf(false) }
    val askNotifications = rememberNotificationPermission { granted ->
        notificationsDenied = !granted
        if (granted) vm.setDisruptionAlerts(true)
    }
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val clearedText = stringResource(R.string.recents_cleared)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Section(stringResource(R.string.appearance)) {
                ChoiceRow(
                    stringResource(R.string.theme),
                    options = listOf(
                        ThemeMode.SYSTEM to stringResource(R.string.theme_system),
                        ThemeMode.LIGHT to stringResource(R.string.theme_light),
                        ThemeMode.DARK to stringResource(R.string.theme_dark),
                    ),
                    selected = theme,
                    onSelect = vm::setTheme,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SwitchRow(stringResource(R.string.dynamic_color), stringResource(R.string.dynamic_color_body), dynamicColor, vm::setDynamicColor)
                }
            }

            Section(stringResource(R.string.language)) {
                if (AppLanguage.supported) {
                    // Read on every composition: the activity is recreated after a change.
                    ChoiceRow(
                        stringResource(R.string.app_language),
                        options = listOf(
                            "" to stringResource(R.string.language_system),
                            "de" to stringResource(R.string.language_de),
                            "it" to stringResource(R.string.language_it),
                            "en" to stringResource(R.string.language_en),
                        ),
                        selected = AppLanguage.get(context),
                        onSelect = { AppLanguage.set(context, it) },
                    )
                }
                ChoiceRow(
                    stringResource(R.string.stop_names),
                    options = listOf(
                        StopNames.AUTO to stringResource(R.string.stop_names_auto),
                        StopNames.GERMAN to stringResource(R.string.stop_names_de),
                        StopNames.ITALIAN to stringResource(R.string.stop_names_it),
                    ),
                    selected = stopNames,
                    onSelect = vm::setStopNames,
                )
            }

            Section(stringResource(R.string.notifications)) {
                if (vm.remindersAvailable) {
                    ChoiceRow(
                        stringResource(R.string.reminder_lead),
                        options = Prefs.REMINDER_LEADS.map { it to stringResource(R.string.reminder_lead_value, it) },
                        selected = reminderLead,
                        onSelect = vm::setReminderLead,
                        footnote = stringResource(R.string.reminder_lead_body),
                    )
                }
                SwitchRow(stringResource(R.string.disruption_alerts), stringResource(R.string.disruption_alerts_body), disruptionAlerts) { on ->
                    // Turning it on asks for notifications first (Android 13+), like setting a reminder.
                    if (on && askNotifications != null) askNotifications() else vm.setDisruptionAlerts(on)
                }
                if (notificationsDenied) {
                    Text(stringResource(R.string.reminder_no_permission), color = StatusColors.late(), style = MaterialTheme.typography.bodySmall)
                }
            }

            // Data kept on the phone: the offline timetable, the offline map and recent searches.
            Section(stringResource(R.string.data)) {
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.offline_timetable), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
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
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                OfflineMapCard()
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                TextButton(
                    onClick = {
                        vm.clearRecents()
                        scope.launch { snackbar.showSnackbar(clearedText) }
                    },
                    enabled = recents.isNotEmpty(),
                    contentPadding = PaddingValues(0.dp),
                ) { Text(stringResource(R.string.clear_recents)) }
            }

            Surface(
                onClick = { vm.open(Screen.About) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    AppLogo(Modifier.size(40.dp))
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.about_app), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(R.string.version_label) + " " + BuildConfig.VERSION_NAME,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                }
            }
        }
    }
}

@Composable
internal fun Card(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(16.dp)) { content() }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        content()
    }
}

@Composable
internal fun KeyValue(k: String, v: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(k, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(v, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun SwitchRow(title: String, body: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Switch) { onChange(!checked) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            body?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** A setting with a few choices: shows the current one, a tap opens the list. */
@Composable
private fun <T> ChoiceRow(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, footnote: String? = null) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { open = true }.padding(vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(
            options.firstOrNull { it.first == selected }?.second.orEmpty(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        footnote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = {
                Column(Modifier.selectableGroup()) {
                    options.forEach { (value, label) ->
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(value == selected, role = Role.RadioButton) {
                                    open = false
                                    if (value != selected) onSelect(value)
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = value == selected, onClick = null)
                            Spacer(Modifier.width(16.dp))
                            Text(label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}
