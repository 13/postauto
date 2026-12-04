package app.postauto.ui

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.postauto.BuildConfig
import app.postauto.R
import app.postauto.core.UpdateInfo
import app.postauto.data.UpdateFailure
import app.postauto.data.UpdateState
import app.postauto.data.Updater

/** About → Updates: version, check, the update's progress, and the daily-check switch. */
@Composable
fun UpdatesCard(updater: Updater) {
    val state by updater.state.collectAsStateWithLifecycle()
    val auto by updater.autoCheck.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    var askPermission by rememberSaveable { mutableStateOf(false) }
    var waitingForPermission by rememberSaveable { mutableStateOf(false) }

    // Back from "Install unknown apps": continue if it was allowed.
    LifecycleResumeEffect(waitingForPermission) {
        if (waitingForPermission) {
            waitingForPermission = false
            if (canInstall(context)) updater.download() else updater.fail(UpdateFailure.NO_PERMISSION)
        }
        onPauseOrDispose {}
    }

    fun update() {
        if (canInstall(context)) updater.download() else askPermission = true
    }

    val s = state
    Card {
        Text(stringResource(R.string.updates), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        KeyValue(stringResource(R.string.version_label), BuildConfig.VERSION_NAME)
        Spacer(Modifier.height(4.dp))
        when (s) {
            UpdateState.Idle -> Unit
            UpdateState.Checking -> Busy(stringResource(R.string.update_checking))
            UpdateState.UpToDate -> Status(stringResource(R.string.update_up_to_date))
            is UpdateState.Available -> {
                Status(stringResource(R.string.update_available, s.info.version, size(context, s.info.apkSize)))
                if (isMetered(context)) Note(stringResource(R.string.update_metered, size(context, s.info.apkSize)))
                Actions(s.info, uri::openUri) { Button(onClick = ::update) { Text(stringResource(R.string.update_action)) } }
            }
            is UpdateState.Downloading -> {
                Status(stringResource(R.string.update_downloading, size(context, s.bytes), size(context, s.info.apkSize)))
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(progress = { s.fraction }, modifier = Modifier.fillMaxWidth())
                TextButton(onClick = updater::cancelDownload) { Text(stringResource(R.string.cancel)) }
            }
            is UpdateState.Verifying -> Progress(stringResource(R.string.update_verifying))
            is UpdateState.Installing -> Progress(stringResource(R.string.update_installing))
            is UpdateState.ReadyToInstall -> {
                Status(stringResource(R.string.update_ready, s.info.version))
                Actions(s.info, uri::openUri) { Button(onClick = updater::install) { Text(stringResource(R.string.update_install)) } }
            }
            is UpdateState.Failed -> {
                Text(failureText(s.reason), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                if (s.detail.isNotBlank() && s.reason == UpdateFailure.INSTALL_FAILED) Note(s.detail)
                val info = s.info
                val retry = @Composable {
                    TextButton(onClick = { if (info != null) update() else updater.checkNow() }) { Text(stringResource(R.string.retry)) }
                }
                if (info != null) Actions(info, uri::openUri, retry) else retry()
            }
        }
        val busy = s is UpdateState.Checking || s is UpdateState.Downloading || s is UpdateState.Verifying || s is UpdateState.Installing
        Spacer(Modifier.height(4.dp))
        OutlinedButton(onClick = updater::checkNow, enabled = !busy) { Text(stringResource(R.string.update_check)) }
        SwitchRow(stringResource(R.string.update_auto), stringResource(R.string.update_auto_body), auto, updater::setAutoCheck)
    }

    if (askPermission) {
        AlertDialog(
            onDismissRequest = { askPermission = false },
            title = { Text(stringResource(R.string.update_permission_title)) },
            text = { Text(stringResource(R.string.update_permission_body)) },
            confirmButton = {
                TextButton(onClick = {
                    askPermission = false
                    waitingForPermission = true
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()),
                    )
                }) { Text(stringResource(R.string.update_open_settings)) }
            },
            dismissButton = { TextButton(onClick = { askPermission = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Home: "Update available: 0.5.0", opens About; closing it hides it until a newer version. */
@Composable
fun UpdateBanner(info: UpdateInfo, onOpen: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier.fillMaxWidth().clickable(onClick = onOpen),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Download, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            Spacer(Modifier.width(12.dp))
            Text(
                stringResource(R.string.update_banner, info.version),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Clear, stringResource(R.string.update_dismiss), tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
    }
}

@Composable
private fun Status(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun Note(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Busy(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
        Status(text)
    }
}

@Composable
private fun Progress(text: String) {
    Status(text)
    Spacer(Modifier.height(6.dp))
    LinearProgressIndicator(Modifier.fillMaxWidth())
}

/** The main action, then "What's new" (the release page in the browser). */
@Composable
private fun Actions(info: UpdateInfo, open: (String) -> Unit, main: @Composable () -> Unit) {
    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        main()
        TextButton(onClick = { open(info.releasePageUrl) }) { Text(stringResource(R.string.update_whats_new)) }
    }
}

@Composable
private fun failureText(f: UpdateFailure): String = stringResource(
    when (f) {
        UpdateFailure.OFFLINE -> R.string.update_failed_offline
        UpdateFailure.CHECK_FAILED -> R.string.update_failed_check
        UpdateFailure.DOWNLOAD_FAILED -> R.string.update_failed_download
        UpdateFailure.NO_CHECKSUM -> R.string.update_failed_no_checksum
        UpdateFailure.CHECKSUM_MISMATCH -> R.string.update_failed_checksum
        UpdateFailure.NOT_AN_APK -> R.string.update_failed_not_apk
        UpdateFailure.WRONG_PACKAGE -> R.string.update_failed_package
        UpdateFailure.NOT_NEWER -> R.string.update_failed_not_newer
        UpdateFailure.WRONG_SIGNATURE -> R.string.update_failed_signature
        UpdateFailure.NO_PERMISSION -> R.string.update_failed_permission
        UpdateFailure.INSTALL_FAILED -> R.string.update_failed_install
    },
)

/** "21 MB", in the phone's locale. */
private fun size(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)

private fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

private fun isMetered(context: Context): Boolean =
    context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true
