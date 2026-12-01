package app.postauto.data

import com.russhwolf.settings.PreferencesSettings
import com.russhwolf.settings.Settings
import okio.BufferedSource
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import okio.source
import java.util.Locale
import java.util.prefs.Preferences

/** Where each OS expects an app's data and cache. */
data class DesktopDirs(val data: Path, val cache: Path) {
    companion object {
        fun resolve(os: String, home: String, env: (String) -> String?): DesktopDirs {
            val o = os.lowercase()
            return when {
                o.startsWith("windows") -> {
                    val roaming = env("APPDATA") ?: "$home\\AppData\\Roaming"
                    val local = env("LOCALAPPDATA") ?: "$home\\AppData\\Local"
                    DesktopDirs(roaming.toPath() / APP, local.toPath() / APP / "cache")
                }
                o.startsWith("mac") -> DesktopDirs(
                    home.toPath() / "Library" / "Application Support" / APP,
                    home.toPath() / "Library" / "Caches" / APP,
                )
                else -> DesktopDirs(
                    (env("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.local/share").toPath() / APP,
                    (env("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.cache").toPath() / APP,
                )
            }
        }

        fun current() = resolve(System.getProperty("os.name"), System.getProperty("user.home"), System::getenv)

        private const val APP = "postauto"
    }
}

/** Desktop (JVM): files in the OS's app-data folder, preferences in java.util.prefs. */
class DesktopPlatform(private val dirs: DesktopDirs = DesktopDirs.current()) : Platform {
    init {
        FileSystem.SYSTEM.createDirectories(dirs.data)
        FileSystem.SYSTEM.createDirectories(dirs.cache)
    }

    override val dataDir: Path get() = dirs.data
    override val cacheDir: Path get() = dirs.cache

    override fun settings(name: String): Settings = PreferencesSettings(Preferences.userRoot().node("app/postauto/$name"))

    override fun language(): String = Locale.getDefault().language

    /** No cheap, reliable check on desktop: try the network and let the timeouts fall back to offline data. */
    override fun isOnline(): Boolean = true

    override fun bundledStations(): BufferedSource =
        (DesktopPlatform::class.java.classLoader.getResourceAsStream(STATIONS) ?: error("$STATIONS missing from the classpath"))
            .source().buffer()

    private companion object {
        const val STATIONS = "composeResources/app.postauto.resources/files/stations.tsv"
    }
}
