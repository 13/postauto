package app.postauto.map

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.postauto.core.Log
import app.postauto.core.MAP_STYLE_URL
import app.postauto.core.OfflineMapArea
import app.postauto.core.OfflineMapError
import app.postauto.core.OfflineMapMeta
import app.postauto.core.OfflineMapProgress
import app.postauto.core.OfflineMapReady
import app.postauto.core.OfflineMapState
import app.postauto.core.PinnedStyle
import app.postauto.core.fetchPinnedStyle
import app.postauto.core.offlineMapError
import app.postauto.core.offlineMapSpaceError
import app.postauto.core.offlineMapSpaceNeeded
import app.postauto.core.sharedHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The optional offline map of South Tyrol: one MapLibre offline region (tile pyramid z0–14 of the ride map's own
 * style), so MapLibre serves its tiles, fonts and sprites from the database. A download runs in [OfflineMapWorker];
 * this object holds the state the Settings card shows and does every MapLibre call (on the main thread, where
 * MapLibre delivers its callbacks).
 *
 * Updates: OpenFreeMap publishes a new planet build about weekly, under new tile URLs. An update downloads a new
 * region next to the one in use and deletes the old one only when the new one is complete. (`OfflineRegion.invalidate`
 * does not help here: it only forces revalidation of the same URLs, and an offline download takes any row already in
 * the database as done.)
 *
 * Without network the ride map uses [offlineStyle]: the style with the tiles of the downloaded build inlined (see
 * `pinStyle`), since the style's TileJSON is refreshed hourly while the map is used online and would soon point at
 * tiles the region does not hold.
 */
object OfflineMaps {
    private val _state = MutableStateFlow(OfflineMapState())
    val state: StateFlow<OfflineMapState> = _state.asStateFlow()

    /** Serialises region changes (download start/end, cancel, delete). */
    private val lock = Mutex()

    /** The region downloading right now (main thread only). It holds the application context, nothing shorter-lived. */
    @SuppressLint("StaticFieldLeak")
    private var active: OfflineRegion? = null

    private fun dir(context: Context) = File(context.filesDir, "offline-map")

    /** The pinned style of the complete region; present exactly while a complete map is installed. */
    private fun styleFile(context: Context) = File(dir(context), "style.json")

    /**
     * The style to show the ride map from the offline region: only when there is no network and a complete map is
     * installed; otherwise null (use [MAP_STYLE_URL]). Reads a file: call off the main thread.
     */
    fun offlineStyle(context: Context): String? {
        if (isOnline(context)) return null
        return styleFile(context).takeIf { it.isFile }?.readText()
    }

    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** The last job failed with [e] (shown until the next start); [neededBytes]: the free space it lacked. */
    fun failed(e: OfflineMapError, neededBytes: Long? = null) = _state.update { it.failed(e, neededBytes) }

    private fun checkSpace(context: Context, missingBytes: Long, updating: Boolean) {
        if (offlineMapSpaceError(context.filesDir.usableSpace, missingBytes, updating) != null) {
            throw NotEnoughSpaceException(offlineMapSpaceNeeded(missingBytes, updating))
        }
    }

    /** Reads the regions from MapLibre's database (Settings opens). */
    suspend fun load(context: Context) = withContext(Dispatchers.Main) {
        lock.withLock {
            if (active != null) return@withLock
            val ours = ours(manager(context))
            val ready = ours.firstOrNull { it.second.completedAt != null }?.let { (r, m) ->
                OfflineMapReady(r.status().completedResourceSize, m.completedAt!!, m.version)
            }
            val pending = ours.firstOrNull { it.second.completedAt == null }?.first?.status()?.toProgress()
            _state.update { it.copy(ready = ready, pending = pending) }
        }
    }

    /**
     * Downloads (or resumes, or updates) the map; returns when it is complete. [onProgress] gets every status.
     * Cancelling the coroutine pauses: the region stays, inactive, and a later call goes on from there.
     */
    suspend fun download(context: Context, onProgress: (OfflineMapProgress) -> Unit) {
        // This build's style and TileJSON: decide the tile version before MapLibre does.
        val pinned = withContext(Dispatchers.IO) { fetchPinnedStyle(sharedHttpClient) }
        var updating = false
        val region = withContext(Dispatchers.Main) {
            lock.withLock {
                val mgr = manager(context)
                val ours = ours(mgr)
                var pending = ours.firstOrNull { it.second.completedAt == null }
                // Tiles of an older build than the style names now: start again.
                if (pending != null && pending.second.version != pinned.version) {
                    pending.first.remove()
                    pending = null
                }
                // Check the disk before MapLibre starts writing: it would fill it up to 0 (an update holds two
                // regions). A resume needs only what is still missing. After the stale region is gone: its space is free.
                updating = ours.any { it.second.completedAt != null }
                val missing = (OfflineMapArea.estimatedBytes - (pending?.first?.status()?.completedResourceSize ?: 0L)).coerceAtLeast(0L)
                checkSpace(context, missing, updating)
                // An offline download takes any row already in the database as done, however old. Put the fresh
                // style and TileJSON there first, so the region gets exactly the tiles the pinned style names.
                mgr.putFresh(pinned)
                val r = pending?.first ?: mgr.create(
                    OfflineTilePyramidRegionDefinition(
                        MAP_STYLE_URL,
                        LatLngBounds.from(OfflineMapArea.NORTH, OfflineMapArea.EAST, OfflineMapArea.SOUTH, OfflineMapArea.WEST),
                        OfflineMapArea.MIN_ZOOM.toDouble(),
                        OfflineMapArea.MAX_ZOOM.toDouble(),
                        context.resources.displayMetrics.density,
                        false,
                    ),
                    OfflineMapMeta(OfflineMapArea.NAME, System.currentTimeMillis(), version = pinned.version).encode(),
                )
                active = r
                _state.update { it.started().let { s -> if (pending == null) s.copy(pending = OfflineMapProgress(0, 0, 0)) else s } }
                r
            }
        }
        val done = try {
            withContext(Dispatchers.Main) { region.awaitComplete(context, onProgress) }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                region.setObserver(null)
                region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                active = null
                _state.update { it.stopped() }
            }
        }
        // Only now does the new map replace the old one: pinned style first, then the metadata, then the old region.
        withContext(Dispatchers.IO) {
            val d = dir(context).apply { mkdirs() }
            val tmp = File(d, "style.json.tmp")
            tmp.writeText(pinned.json)
            if (!tmp.renameTo(styleFile(context))) throw IOException("cannot store the offline style")
        }
        withContext(Dispatchers.Main) {
            lock.withLock {
                val now = System.currentTimeMillis()
                val meta = OfflineMapMeta.decode(region.metadata) ?: OfflineMapMeta(OfflineMapArea.NAME, now, version = pinned.version)
                region.setMetadata(meta.copy(completedAt = now).encode())
                val mgr = manager(context)
                val old = ours(mgr).filter { it.first.id != region.id }
                for ((r, _) in old) r.remove()
                _state.update { it.completed(OfflineMapReady(done.completedResourceSize, now, pinned.version)) }
                Log.i("offlinemap", "complete: ${done.completedResourceCount} resources, ${done.completedResourceSize} bytes, build ${pinned.version}")
                if (old.isNotEmpty()) mgr.pack()
            }
        }
    }

    /** Drops an unfinished download (the job must be stopped first); a complete map stays. */
    suspend fun cancelPending(context: Context) = withContext(Dispatchers.Main) {
        lock.withLock {
            stopActive()
            val mgr = manager(context)
            for ((r, m) in ours(mgr)) if (m.completedAt == null) r.remove()
            _state.update { it.cancelled() }
            mgr.pack()
        }
    }

    /** Deletes the offline map, complete or not. */
    suspend fun delete(context: Context) = withContext(Dispatchers.Main) {
        lock.withLock {
            stopActive()
            val mgr = manager(context)
            for ((r, _) in ours(mgr)) r.remove()
            withContext(Dispatchers.IO) { dir(context).deleteRecursively() }
            _state.update { it.deleted() }
            // A deleted region's tiles become ordinary cache (MapLibre trims it to 50 MB): clear that too, so Delete
            // frees the space and the map really needs the network again.
            mgr.clearCache()
            mgr.pack()
        }
    }

    private fun stopActive() {
        active?.let {
            it.setObserver(null)
            it.setDownloadState(OfflineRegion.STATE_INACTIVE)
        }
        active = null
    }

    // --- MapLibre, main thread ---------------------------------------------------------------------------------

    private fun manager(context: Context): OfflineManager {
        MapLibre.getInstance(context.applicationContext)
        return OfflineManager.getInstance(context.applicationContext).apply {
            // Only counts tiles of Mapbox-hosted sources (none here), but a default limit must never stop us.
            setOfflineMapboxTileCountLimit(Long.MAX_VALUE)
        }
    }

    private suspend fun ours(mgr: OfflineManager): List<Pair<OfflineRegion, OfflineMapMeta>> =
        mgr.regions().mapNotNull { r -> OfflineMapMeta.decode(r.metadata)?.let { r to it } }

    private suspend fun OfflineManager.regions(): Array<OfflineRegion> = suspendCancellableCoroutine { c ->
        listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) = c.resume(offlineRegions ?: emptyArray())
            override fun onError(error: String) = c.resumeWithException(IOException(error))
        })
    }

    private suspend fun OfflineManager.create(def: OfflineTilePyramidRegionDefinition, meta: ByteArray): OfflineRegion =
        suspendCancellableCoroutine { c ->
            createOfflineRegion(def, meta, object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) = c.resume(offlineRegion)
                override fun onError(error: String) = c.resumeWithException(IOException(error))
            })
        }

    /** The style and TileJSON as just fetched, usable for an hour (as the server says). Timestamps in seconds. */
    private fun OfflineManager.putFresh(p: PinnedStyle) {
        val now = System.currentTimeMillis() / 1000
        putResourceWithUrl(MAP_STYLE_URL, p.style.encodeToByteArray(), now, now + 3600, null, false)
        putResourceWithUrl(p.tileJsonUrl, p.tileJson.encodeToByteArray(), now, now + 3600, null, false)
    }

    private suspend fun OfflineManager.clearCache() = suspendCancellableCoroutine { c ->
        clearAmbientCache(object : OfflineManager.FileSourceCallback {
            override fun onSuccess() = c.resume(Unit)
            override fun onError(message: String) {
                Log.w("offlinemap", "clearing the cache failed: $message")
                c.resume(Unit)
            }
        })
    }

    /** Gives the space of deleted regions back to the system (SQLite keeps freed pages otherwise); best effort. */
    private suspend fun OfflineManager.pack() = suspendCancellableCoroutine { c ->
        packDatabase(object : OfflineManager.FileSourceCallback {
            override fun onSuccess() = c.resume(Unit)
            override fun onError(message: String) {
                Log.w("offlinemap", "pack failed: $message")
                c.resume(Unit)
            }
        })
    }

    private suspend fun OfflineRegion.status(): OfflineRegionStatus = suspendCancellableCoroutine { c ->
        getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
            override fun onStatus(status: OfflineRegionStatus?) =
                if (status != null) c.resume(status) else c.resumeWithException(IOException("no status"))
            override fun onError(error: String?) = c.resumeWithException(IOException(error))
        })
    }

    private suspend fun OfflineRegion.remove() = suspendCancellableCoroutine { c ->
        delete(object : OfflineRegion.OfflineRegionDeleteCallback {
            override fun onDelete() = c.resume(Unit)
            override fun onError(error: String) = c.resumeWithException(IOException(error))
        })
    }

    private suspend fun OfflineRegion.setMetadata(bytes: ByteArray) = suspendCancellableCoroutine { c ->
        updateMetadata(bytes, object : OfflineRegion.OfflineRegionUpdateMetadataCallback {
            override fun onUpdate(metadata: ByteArray) = c.resume(Unit)
            override fun onError(error: String) = c.resumeWithException(IOException(error))
        })
    }

    private fun OfflineRegionStatus.toProgress() = OfflineMapProgress(completedResourceSize, completedResourceCount, requiredResourceCount)

    /**
     * Activates the download and suspends until it is complete. MapLibre retries failed requests itself; a
     * download that makes no progress for [STALL_MS] fails with [StalledException] (the worker retries later), or,
     * when the disk has no room left for it (MapLibre stalls on a full disk), with [NotEnoughSpaceException]. That
     * check is never doubled for an update: the old region already sits on the disk, so the bytes still missing are
     * all that has to fit; doubling them reported a server stall as a full disk (not retried) with 350 MB free.
     */
    private suspend fun OfflineRegion.awaitComplete(context: Context, onProgress: (OfflineMapProgress) -> Unit): OfflineRegionStatus = coroutineScope {
        var lastChange = System.currentTimeMillis()
        var lastCount = -1L
        val watchdog = launch {
            while (true) {
                delay(30_000)
                if (System.currentTimeMillis() - lastChange > STALL_MS) {
                    val missing = (OfflineMapArea.estimatedBytes - status().completedResourceSize).coerceAtLeast(0L)
                    checkSpace(context, missing, updating = false)
                    throw StalledException()
                }
            }
        }
        try {
            suspendCancellableCoroutine { c ->
                setObserver(object : OfflineRegion.OfflineRegionObserver {
                    override fun onStatusChanged(status: OfflineRegionStatus) {
                        if (status.completedResourceCount != lastCount) {
                            lastCount = status.completedResourceCount
                            lastChange = System.currentTimeMillis()
                        }
                        val p = status.toProgress()
                        _state.update { it.progress(p) }
                        onProgress(p)
                        if (status.isComplete && c.isActive) c.resume(status)
                    }

                    override fun onError(error: OfflineRegionError) {
                        Log.w("offlinemap", "${error.reason}: ${error.message}")
                        _state.update { it.failed(offlineMapError(error.reason, error.message)) }
                    }

                    override fun mapboxTileCountLimitExceeded(limit: Long) {
                        if (c.isActive) c.resumeWithException(IOException("tile count limit $limit"))
                    }
                })
                setDownloadState(OfflineRegion.STATE_ACTIVE)
            }
        } finally {
            watchdog.cancel()
        }
    }

    private const val STALL_MS = 5 * 60_000L
}

/** Too little free storage for the download (or the disk filled up while it ran): retrying cannot help. */
class NotEnoughSpaceException(val neededBytes: Long) : IOException("not enough free storage for the offline map: $neededBytes bytes needed")

/** No progress for minutes although the network is up: the server or MapLibre is stuck; try again later. */
class StalledException : IOException("offline map download stalled")
