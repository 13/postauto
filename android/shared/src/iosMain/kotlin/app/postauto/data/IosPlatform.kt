package app.postauto.data

import com.russhwolf.settings.NSUserDefaultsSettings
import com.russhwolf.settings.Settings
import okio.BufferedSource
import okio.FileSystem
import okio.Path
import okio.buffer
import okio.Path.Companion.toPath
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager
import platform.Foundation.NSLocale
import platform.Foundation.NSSearchPathDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask
import platform.Foundation.preferredLanguages

/** iOS: files under Application Support / Caches, preferences in NSUserDefaults. */
class IosPlatform : Platform {
    override val dataDir: Path = appDir(NSApplicationSupportDirectory)
    override val cacheDir: Path = appDir(NSCachesDirectory)

    override fun settings(name: String): Settings = NSUserDefaultsSettings(NSUserDefaults(suiteName = "app.postauto.$name"))

    override fun language(): String =
        (NSLocale.preferredLanguages.firstOrNull() as? String)?.substringBefore('-') ?: "en"

    /** No cheap, reliable check: try the network and let the timeouts fall back to offline data. */
    override fun isOnline(): Boolean = true

    /** stations.tsv is copied into the app bundle by the Xcode project (iosApp/project.yml). */
    override fun bundledStations(): BufferedSource {
        val path = NSBundle.mainBundle.pathForResource("stations", "tsv") ?: error("stations.tsv missing from the app bundle")
        return FileSystem.SYSTEM.source(path.toPath()).buffer()
    }

    private fun appDir(kind: NSSearchPathDirectory): Path {
        val base = NSFileManager.defaultManager.URLsForDirectory(kind, NSUserDomainMask).first() as NSURL
        val dir = base.path!!.toPath() / "postauto"
        FileSystem.SYSTEM.createDirectories(dir)
        return dir
    }
}
