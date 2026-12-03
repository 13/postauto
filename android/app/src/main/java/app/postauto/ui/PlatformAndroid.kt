package app.postauto.ui

import android.Manifest
import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.datetime.toInstant
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.CalendarContract
import androidx.compose.ui.res.stringResource
import app.postauto.R
import app.postauto.core.ZONE
import app.postauto.presentation.CalendarEvent
import app.postauto.presentation.RideWords
import kotlinx.datetime.LocalDateTime

@Composable
fun rememberLocator(): Locator? {
    val context = LocalContext.current.applicationContext
    return remember(context) { AndroidLocator(context) }
}

@Composable
fun rememberLocationPermission(onResult: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val result by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        result(r.values.any { it })
    }
    return { if (AndroidLocator.hasPermission(context)) result(true) else launcher.launch(AndroidLocator.PERMISSIONS) }
}

@Composable
fun rememberNotificationPermission(onResult: (Boolean) -> Unit): (() -> Unit)? {
    if (Build.VERSION.SDK_INT < 33) return null
    val context = LocalContext.current
    val result by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { result(it) }
    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    return if (granted) null else ({ launcher.launch(Manifest.permission.POST_NOTIFICATIONS) })
}

@Composable
fun platformColorScheme(dark: Boolean): ColorScheme? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val context = LocalContext.current
    return if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
}

/**
 * The app's own language (Android 13+, via the system's per-app language; the same setting as
 * Settings › Apps › postauto › Language). Older Android: not offered, the app follows the phone.
 */
object AppLanguage {
    val supported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /** "" = system default, else a language tag from res/xml/locales_config.xml. */
    fun get(context: Context): String {
        if (!supported) return ""
        val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
        return if (locales.isEmpty) "" else locales[0].language
    }

    /** Recreates the activity in the new language. */
    fun set(context: Context, tag: String) {
        if (!supported) return
        context.getSystemService(LocaleManager::class.java).applicationLocales =
            if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
    }
}

/** The words of a shared ride text, in the app language. */
@Composable
fun rideWords(): RideWords = RideWords(
    platform = stringResource(R.string.platform),
    track = stringResource(R.string.track),
    transfer = stringResource(R.string.transfer),
    walk = stringResource(R.string.walk),
    cancelled = stringResource(R.string.cancelled),
)

/** The system share sheet with [text]. */
fun shareText(context: Context, text: String, title: String) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, title))
}

/** Opens the calendar app's "new event" screen filled with [e] (no permission needed); false without a calendar app. */
fun addToCalendar(context: Context, e: CalendarEvent): Boolean {
    fun ms(t: LocalDateTime) = t.toInstant(ZONE).toEpochMilliseconds()
    val insert = Intent(Intent.ACTION_INSERT)
        .setData(CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.Events.TITLE, e.title)
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, ms(e.start))
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, ms(e.end))
        .putExtra(CalendarContract.Events.EVENT_LOCATION, e.location)
        .putExtra(CalendarContract.Events.DESCRIPTION, e.notes)
        .putExtra(CalendarContract.Events.EVENT_TIMEZONE, ZONE.id)
    return try {
        context.startActivity(insert)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
