package app.postauto.core

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.http.isSuccess
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToLong
import kotlin.math.tan

// The optional offline map of South Tyrol (Android: a MapLibre offline region of the ride map's own style). What
// can be decided without a platform lives here: the area, the size estimate, the region's metadata, the style
// pinned to the downloaded tile version, and the state the Settings card shows.

/** OpenFreeMap's "liberty" style, the ride map's style. */
const val MAP_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

/**
 * The ride map's last resort when [MAP_STYLE_URL] cannot load (no network and no offline map, or the server fails):
 * a plain land-coloured background without tiles or fonts, so the ride's way, stops and buses still show (without
 * text: the stop cards name them).
 */
const val PLAIN_MAP_STYLE = """{"version":8,"name":"plain","sources":{},""" +
    """"layers":[{"id":"background","type":"background","paint":{"background-color":"#F2EFE9"}}]}"""

/** The vector source of [MAP_STYLE_URL] whose tiles are versioned (a new planet build about every week). */
const val MAP_VECTOR_SOURCE = "openmaptiles"

/** South Tyrol with a margin (the STA network, incl. lines to the borders), zoom 0–14 (the vector tiles' maximum). */
object OfflineMapArea {
    const val WEST = 10.38
    const val SOUTH = 46.22
    const val EAST = 12.48
    const val NORTH = 47.10
    const val MIN_ZOOM = 0
    const val MAX_ZOOM = 14
    const val NAME = "South Tyrol"

    /** Vector tiles in the area: 7,624. */
    val tiles: Long get() = tileCount(WEST, SOUTH, EAST, NORTH, MIN_ZOOM, MAX_ZOOM)

    /** What a download needs on disk and over the network, see [estimateOfflineMapBytes]. */
    val estimatedBytes: Long get() = estimateOfflineMapBytes(tiles)
}

/** Web-Mercator (XYZ) tiles covering the box at zooms [minZoom]..[maxZoom], counted as MapLibre's tile pyramid does. */
fun tileCount(west: Double, south: Double, east: Double, north: Double, minZoom: Int, maxZoom: Int): Long {
    var total = 0L
    for (z in minZoom..maxZoom) {
        val n = 1L shl z
        val x0 = tileX(west, n)
        val x1 = tileX(east, n)
        val y0 = tileY(north, n)
        val y1 = tileY(south, n)
        total += (x1 - x0 + 1) * (y1 - y0 + 1)
    }
    return total
}

private fun tileX(lon: Double, n: Long): Long = floor((lon + 180.0) / 360.0 * n).toLong().coerceIn(0, n - 1)

private fun tileY(lat: Double, n: Long): Long {
    val r = lat * PI / 180.0
    return floor((1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * n).toLong().coerceIn(0, n - 1)
}

/**
 * Average vector tile in the area, from a download on the emulator (Dec 2026: 7,929 resources, 104 MB fetched, a
 * 112 MB database; estimate 110 MB). Alpine
 * valleys are lighter than cities, so this is below OpenFreeMap's planet average at zoom 14.
 */
const val AVG_TILE_BYTES = 13_100L

/** The rest of a download: fonts (3 Noto Sans stacks, non-CJK ranges), sprites, style, TileJSON, shaded relief. */
const val OFFLINE_MAP_FIXED_BYTES = 10_000_000L

fun estimateOfflineMapBytes(tiles: Long): Long = tiles * AVG_TILE_BYTES + OFFLINE_MAP_FIXED_BYTES

/** Whole megabytes (10^6), rounded: "120 MB" in every text. */
fun megabytes(bytes: Long): Long = (bytes / 1_000_000.0).roundToLong()

/**
 * Stored with the region (MapLibre keeps opaque bytes): [createdAt] when the download began, [completedAt] when it
 * finished (null = still downloading or paused), [version] the planet build its tiles are from (see [tileVersion]).
 */
data class OfflineMapMeta(
    val name: String,
    val createdAt: Long,
    val completedAt: Long? = null,
    val version: String? = null,
) {
    fun encode(): ByteArray = buildJsonObject {
        put("name", name)
        put("created", createdAt)
        put("completed", completedAt)
        put("version", version)
    }.toString().encodeToByteArray()

    companion object {
        /** null for bytes that are not ours (another region, a damaged record). */
        fun decode(bytes: ByteArray?): OfflineMapMeta? {
            if (bytes == null || bytes.isEmpty()) return null
            return try {
                val o = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
                OfflineMapMeta(
                    name = o["name"]?.jsonPrimitive?.content ?: return null,
                    createdAt = o["created"]?.jsonPrimitive?.long ?: return null,
                    completedAt = o["completed"]?.jsonPrimitive?.longOrNull,
                    version = o["version"].stringOrNull(),
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}

private fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content

/** The planet build in a tile URL: ".../planet/20261122_124456_pt/{z}/{x}/{y}.pbf" → "20261122_124456_pt". */
fun tileVersion(tileUrl: String): String? =
    // "\}" escaped too: Android's ICU regex refuses a bare "}".
    Regex("""/planet/([^/]+)/\{z\}/""").find(tileUrl)?.groupValues?.get(1)

/**
 * The style with its vector source pointing straight at the tiles of one planet build, for showing the map from the
 * offline region without network. The style itself names a TileJSON URL that MapLibre refreshes (hourly) whenever the
 * map is used online; once OpenFreeMap has moved on to a new build, that TileJSON names tile URLs the region does not
 * hold. With the tiles inlined the URLs are exactly the downloaded ones. The attribution comes along.
 */
data class PinnedStyle(
    val version: String,
    /** The pinned style. */
    val json: String,
    /** As fetched: the style, its vector TileJSON and that TileJSON's URL. */
    val style: String,
    val tileJson: String,
    val tileJsonUrl: String,
)

class MapStyleException(message: String) : IOException(message)

fun pinStyle(styleJson: String, tileJson: String, tileJsonUrl: String = ""): PinnedStyle {
    val style = Json.parseToJsonElement(styleJson).jsonObject
    val tj = Json.parseToJsonElement(tileJson).jsonObject
    val tiles = tj["tiles"]?.jsonArray ?: throw MapStyleException("TileJSON without tiles")
    val version = tiles.firstNotNullOfOrNull { tileVersion(it.jsonPrimitive.content) } ?: throw MapStyleException("no tile version")
    val sources = style["sources"]?.jsonObject ?: throw MapStyleException("style without sources")
    if (MAP_VECTOR_SOURCE !in sources) throw MapStyleException("style without $MAP_VECTOR_SOURCE")
    val inline = buildJsonObject {
        put("type", "vector")
        put("tiles", tiles)
        tj["minzoom"]?.let { put("minzoom", it) }
        tj["maxzoom"]?.let { put("maxzoom", it) }
        tj["attribution"]?.let { put("attribution", it) }
    }
    val pinned = JsonObject(style + ("sources" to JsonObject(sources + (MAP_VECTOR_SOURCE to inline))))
    return PinnedStyle(version, pinned.toString(), styleJson, tileJson, tileJsonUrl)
}

/** Fetches the style and its vector TileJSON and pins them ([pinStyle]); throws [IOException] on failure. */
suspend fun fetchPinnedStyle(http: HttpClient, styleUrl: String = MAP_STYLE_URL): PinnedStyle {
    val style = fetchText(http, styleUrl)
    val tileJsonUrl = Json.parseToJsonElement(style).jsonObject["sources"]?.jsonObject?.get(MAP_VECTOR_SOURCE)
        ?.jsonObject?.get("url").stringOrNull() ?: throw MapStyleException("no TileJSON URL")
    return pinStyle(style, fetchText(http, tileJsonUrl), tileJsonUrl)
}

private suspend fun fetchText(http: HttpClient, url: String): String {
    val r = http.get(url)
    if (!r.status.isSuccess()) throw IOException("HTTP ${r.status.value} for $url")
    return r.boundedText()
}

// --- State of the Settings card -------------------------------------------------------------------------------

/** A complete offline map in use. */
data class OfflineMapReady(val sizeBytes: Long, val downloadedAt: Long, val version: String?)

/** A download not finished yet (first one, or an update next to [OfflineMapState.ready]). */
data class OfflineMapProgress(val bytes: Long, val completed: Long, val required: Long) {
    /** 0..1; null while MapLibre has not counted the resources yet. */
    val fraction: Float? get() = if (required <= 0) null else (completed.toFloat() / required).coerceIn(0f, 1f)
    val percent: Int? get() = fraction?.let { (it * 100).toInt() }
}

/** The download job: none, queued until its network comes (Wi-Fi only, or any network), or running. */
enum class OfflineMapRun { IDLE, WAITING_WIFI, WAITING_NETWORK, RUNNING }

enum class OfflineMapError { CONNECTION, SERVER, STORAGE, OTHER }

enum class OfflineMapPhase { NOT_DOWNLOADED, WAITING, DOWNLOADING, PAUSED, READY }

/**
 * What the Settings card shows. [ready] and [pending] can both be set: an update downloads next to the map in use
 * and replaces it only when complete. [error] is the last problem of the running or last job.
 */
data class OfflineMapState(
    val ready: OfflineMapReady? = null,
    val pending: OfflineMapProgress? = null,
    val run: OfflineMapRun = OfflineMapRun.IDLE,
    val error: OfflineMapError? = null,
    /** With a [OfflineMapError.STORAGE] error: the free space the download needs (null: not known, estimate it). */
    val neededBytes: Long? = null,
) {
    val phase: OfflineMapPhase
        get() = when {
            run == OfflineMapRun.RUNNING -> OfflineMapPhase.DOWNLOADING
            run != OfflineMapRun.IDLE -> OfflineMapPhase.WAITING
            pending != null -> OfflineMapPhase.PAUSED
            ready != null -> OfflineMapPhase.READY
            else -> OfflineMapPhase.NOT_DOWNLOADED
        }

    /** A job can be started (Download, Resume, Update); otherwise one is queued or running. */
    val canStart: Boolean get() = run == OfflineMapRun.IDLE

    fun started(): OfflineMapState = copy(run = OfflineMapRun.RUNNING, error = null, neededBytes = null, pending = pending ?: OfflineMapProgress(0, 0, 0))

    fun progress(p: OfflineMapProgress): OfflineMapState = copy(pending = p, run = OfflineMapRun.RUNNING)

    /** A resource failed: MapLibre keeps retrying; shown until the next progress. */
    fun failed(e: OfflineMapError, neededBytes: Long? = null): OfflineMapState = copy(error = e, neededBytes = neededBytes)

    fun completed(r: OfflineMapReady): OfflineMapState = OfflineMapState(ready = r)

    /** The job stopped (paused, network lost, or failed): what is downloaded stays. */
    fun stopped(): OfflineMapState = copy(run = OfflineMapRun.IDLE)

    /** The job is queued; [wifi]: it waits for an unmetered network. */
    fun queued(wifi: Boolean): OfflineMapState =
        if (run == OfflineMapRun.RUNNING) this else copy(run = if (wifi) OfflineMapRun.WAITING_WIFI else OfflineMapRun.WAITING_NETWORK)

    /** The unfinished download is dropped (Cancel); a map in use stays. */
    fun cancelled(): OfflineMapState = copy(pending = null, run = OfflineMapRun.IDLE, error = null, neededBytes = null)

    fun deleted(): OfflineMapState = OfflineMapState()
}

/** Space kept free beyond the download itself, so the system and other apps never run out of storage because of us. */
private const val OFFLINE_MAP_RESERVE_BYTES = 200_000_000L

/**
 * The free space a download of [estimateBytes] still needs: the estimate plus a reserve. An [updating] map (a region
 * exists and a newer one is fetched) needs twice the estimate: the old region stays until the new one is complete.
 * For a resume pass only the bytes still missing. The Settings message shows this number, so it is one formula.
 */
fun offlineMapSpaceNeeded(estimateBytes: Long, updating: Boolean): Long =
    estimateBytes * (if (updating) 2 else 1) + OFFLINE_MAP_RESERVE_BYTES

/**
 * [OfflineMapError.STORAGE] when [usableBytes] is below [offlineMapSpaceNeeded], else null. Without this check
 * MapLibre fills the disk to 0 and the failure looks like a server error.
 */
fun offlineMapSpaceError(usableBytes: Long, estimateBytes: Long, updating: Boolean): OfflineMapError? =
    if (usableBytes < offlineMapSpaceNeeded(estimateBytes, updating)) OfflineMapError.STORAGE else null

/** A MapLibre error reason ("REASON_CONNECTION", …) as shown to the user; [message] helps to spot a full disk. */
fun offlineMapError(reason: String, message: String?): OfflineMapError = when {
    message != null && (message.contains("SQLITE_FULL", true) || message.contains("No space", true) || message.contains("disk is full", true)) ->
        OfflineMapError.STORAGE
    reason == "REASON_CONNECTION" -> OfflineMapError.CONNECTION
    reason == "REASON_SERVER" || reason == "REASON_NOT_FOUND" -> OfflineMapError.SERVER
    else -> OfflineMapError.OTHER
}
