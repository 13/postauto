package app.postauto.ui

import android.content.ClipData
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.postauto.BuildConfig
import app.postauto.R
import app.postauto.data.Updater
import app.postauto.presentation.AboutInfo
import app.postauto.presentation.MainViewModel
import app.postauto.presentation.currentDebugReport
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(vm: MainViewModel, updater: Updater?) {
    val uri = LocalUriHandler.current
    val clipboard = LocalClipboard.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val copied = stringResource(R.string.copied)
    val context = LocalContext.current
    val debugTitle = stringResource(R.string.send_debug_log)
    val buildDate = runCatching { LocalDate.parse(BuildConfig.BUILD_DATE).mediumDate() }.getOrDefault(BuildConfig.BUILD_DATE)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.about)) },
                navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                AppLogo(Modifier.size(96.dp))
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
                Text(
                    stringResource(R.string.tagline),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }

            Card {
                KeyValue(stringResource(R.string.version_label), "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                KeyValue(stringResource(R.string.build_date_label), buildDate)
                // Tap to copy: handy for bug reports.
                Box(
                    Modifier.clickable {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("commit", BuildConfig.GIT_COMMIT)))
                            snackbar.showSnackbar(copied)
                        }
                    },
                ) { KeyValue(stringResource(R.string.commit_label), BuildConfig.GIT_COMMIT) }
                KeyValue(stringResource(R.string.licence_label), AboutInfo.LICENCE)
                TextButton(onClick = { uri.openUri(AboutInfo.SOURCE_URL) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    Text(stringResource(R.string.source_code))
                }
            }

            updater?.let { UpdatesCard(it) }

            Card {
                Text(stringResource(R.string.send_debug_log), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.send_debug_log_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(onClick = { shareText(context, debugLog(), debugTitle) }) {
                    Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.send_debug_log))
                }
            }

            Card {
                Text(stringResource(R.string.data_sources), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.about_body), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** "Send debug log": versions, device and the recent log lines (which hold no stops, favourites or positions). */
private fun debugLog(): String = currentDebugReport(
    app = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), ${BuildConfig.BUILD_TYPE}, commit ${BuildConfig.GIT_COMMIT}, built ${BuildConfig.BUILD_DATE}",
    device = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Locale.getDefault().toLanguageTag()}",
)

/** The launcher icon (bus on brand yellow), for in-app use. */
@Composable
fun AppLogo(modifier: Modifier = Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(percent = 28)).background(colorResource(R.color.brand)),
        contentAlignment = Alignment.Center,
    ) {
        // The adaptive-icon foreground has a 108dp canvas with the bus in the middle ~57dp: scale up a little.
        Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.fillMaxSize().scale(1.2f))
    }
}
