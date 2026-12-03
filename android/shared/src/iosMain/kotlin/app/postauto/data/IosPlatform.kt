package app.postauto.data

import com.russhwolf.settings.NSUserDefaultsSettings
import com.russhwolf.settings.Settings
import app.postauto.core.log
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
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask
import platform.Foundation.preferredLanguages
import platform.Network.nw_path_get_status
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.darwin.dispatch_queue_create
import kotlin.concurrent.AtomicInt
import kotlinx.cinterop.ExperimentalForeignApi

/** iOS: files under Application Support / Caches, preferences in NSUserDefaults. */
class IosPlatform : Platform {
    override val dataDir: Path = appDir(NSApplicationSupportDirectory).also(::excludeFromBackup)
    override val cacheDir: Path = appDir(NSCachesDirectory)

    override fun settings(name: String): Settings = NSUserDefaultsSettings(NSUserDefaults(suiteName = "app.postauto.$name"))

    override fun language(): String =
        (NSLocale.preferredLanguages.firstOrNull() as? String)?.substringBefore('-') ?: "en"

    /** Last path status from the monitor; optimistic until its first callback (try the network, time out to offline data). */
    private val online = AtomicInt(1)

    @OptIn(ExperimentalForeignApi::class)
    private val monitor = nw_path_monitor_create().also { m ->
        nw_path_monitor_set_update_handler(m) { path ->
            online.value = if (nw_path_get_status(path) == nw_path_status_satisfied) 1 else 0
        }
        nw_path_monitor_set_queue(m, dispatch_queue_create("app.postauto.network", null))
        nw_path_monitor_start(m)
    }

    override fun isOnline(): Boolean = online.value != 0

    /** stations.tsv is copied into the app bundle by the Xcode project (iosApp/project.yml). */
    override fun bundledStations(): BufferedSource {
        val path = NSBundle.mainBundle.pathForResource("stations", "tsv") ?: error("stations.tsv missing from the app bundle")
        return FileSystem.SYSTEM.source(path.toPath()).buffer()
    }

    /** The timetable is re-downloadable: keep it out of iCloud / device backups. */
    @OptIn(ExperimentalForeignApi::class)
    private fun excludeFromBackup(dir: Path) {
        val ok = NSURL.fileURLWithPath(dir.toString()).setResourceValue(true, NSURLIsExcludedFromBackupKey, null)
        if (!ok) log("could not exclude $dir from backup")
    }

    private fun appDir(kind: NSSearchPathDirectory): Path {
        val base = NSFileManager.defaultManager.URLsForDirectory(kind, NSUserDomainMask).first() as NSURL
        val dir = base.path!!.toPath() / "postauto"
        FileSystem.SYSTEM.createDirectories(dir)
        return dir
    }
}
