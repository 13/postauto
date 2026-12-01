package app.postauto.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.edit
import com.russhwolf.settings.Settings
import com.russhwolf.settings.SharedPreferencesSettings
import okio.BufferedSource
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import okio.source
import java.util.Locale

/** Same files and preference names as before the move to shared code, so existing installs keep their data. */
class AndroidPlatform(private val context: Context) : Platform {
    override val dataDir: Path = context.getDatabasePath(TimetableStore.DB_NAME).parentFile!!.path.toPath()
    override val cacheDir: Path = context.cacheDir.path.toPath()

    override fun settings(name: String): Settings {
        val sp = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val settings = SharedPreferencesSettings(sp)
        if (name == "reminders" && sp.contains(LEGACY_REMINDERS)) {
            Reminders.migrateLegacy(settings, sp.getStringSet(LEGACY_REMINDERS, null))
            sp.edit { remove(LEGACY_REMINDERS) }
        }
        return settings
    }

    override fun language(): String = Locale.getDefault().language

    override fun isOnline(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override fun bundledStations(): BufferedSource = context.assets.open("composeResources/app.postauto.resources/files/stations.tsv").source().buffer()

    private companion object {
        const val LEGACY_REMINDERS = "list"
    }
}
