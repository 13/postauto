package app.postauto.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import app.postauto.R
import app.postauto.presentation.ShareCard
import app.postauto.presentation.ShareWords
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The words of the share image and the board text, in the app language. */
@Composable
fun shareWords(): ShareWords {
    val ride = rideWords()
    val res = LocalResources.current
    return ShareWords(
        ride = ride,
        departures = stringResource(R.string.departures),
        connections = stringResource(R.string.connections),
        onTime = stringResource(R.string.on_time),
        now = stringResource(R.string.now_short),
        departed = stringResource(R.string.departed_short),
        noLiveData = stringResource(R.string.no_live_data),
        strikeGuaranteed = stringResource(R.string.strike_guaranteed),
        strikeMayBeCancelled = stringResource(R.string.strike_may_be_cancelled),
        platformChanged = stringResource(R.string.platform_changed, "%1\$s", "%2\$s"),
        trackChanged = stringResource(R.string.track_changed, "%1\$s", "%2\$s"),
        minutes = { res.getString(R.string.minutes_short, it) },
        duration = { p ->
            if (p.hours == 0L) res.getString(R.string.minutes_short, p.minutes.toInt())
            else res.getString(R.string.hours_minutes, p.hours.toInt(), p.minutes.toString().padStart(2, '0'))
        },
        changes = { n -> if (n == 0) res.getString(R.string.direct) else res.getQuantityString(R.plurals.transfers, n, n) },
        stops = { n -> res.getQuantityString(R.plurals.share_stops_between, n, n) },
        date = { it.weekdayDate() },
    )
}

/**
 * Shares [card] as a PNG with [text] as its caption (and the text alone for apps that take no image): renders it off
 * the main thread into `cache/share/`, then opens the system share sheet. Shared files older than a few minutes are
 * deleted on the way, so the folder does not grow; a file just handed to another app is kept that long.
 */
@Composable
fun rememberImageSharer(): (card: ShareCard?, text: String) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val title = stringResource(R.string.share)
    val failed = stringResource(R.string.share_failed)
    return remember(context, scope, title, failed) {
        { card, text ->
            scope.launch {
                val file = card?.let {
                    try {
                        withContext(Dispatchers.Default) { ShareFiles.write(context, ShareImage.render(it)) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        app.postauto.core.Log.w("share", "image failed: ${e::class.simpleName}: ${e.message}")
                        Toast.makeText(context, failed, Toast.LENGTH_SHORT).show()
                        null
                    }
                }
                ShareFiles.share(context, file, text, title)
            }
        }
    }
}

object ShareFiles {
    private const val DIR = "share"
    private const val KEEP_MS = 5 * 60_000L

    /** The FileProvider authority (manifest: `${applicationId}.share`). */
    fun authority(context: Context) = context.packageName + ".share"

    /** Writes [bitmap] as `cache/share/postauto-<time>.png` after removing earlier files older than [KEEP_MS]. */
    fun write(context: Context, bitmap: Bitmap): File {
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        val now = System.currentTimeMillis()
        dir.listFiles()?.filter { now - it.lastModified() > KEEP_MS }?.forEach { it.delete() }
        val file = File(dir, "postauto-$now.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file
    }

    /** The share sheet: the image [file] (when there is one) with [text] as caption, else the text alone. */
    fun share(context: Context, file: File?, text: String, title: String) {
        if (file == null) {
            shareText(context, text, title)
            return
        }
        val uri = FileProvider.getUriForFile(context, authority(context), file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("image/png")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TEXT, text)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // The chooser shows the image as its preview and passes the read permission on.
        send.clipData = ClipData.newUri(context.contentResolver, file.name, uri)
        val chooser = Intent.createChooser(send, title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(chooser)
    }
}
