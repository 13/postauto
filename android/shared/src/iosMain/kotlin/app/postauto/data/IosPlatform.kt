package app.postauto.data

import app.postauto.resources.Res
import com.russhwolf.settings.NSUserDefaultsSettings
import com.russhwolf.settings.Settings
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.BufferedSource
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSApplicationSupportDirectory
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

    // Read through the resources API: the bundle layout of Compose resources is its business, not ours.
    override fun bundledStations(): BufferedSource = Buffer().write(runBlocking { Res.readBytes("files/stations.tsv") })

    private fun appDir(kind: NSSearchPathDirectory): Path {
        val base = NSFileManager.defaultManager.URLsForDirectory(kind, NSUserDomainMask).first() as NSURL
        val dir = base.path!!.toPath() / "postauto"
        FileSystem.SYSTEM.createDirectories(dir)
        return dir
    }
}
