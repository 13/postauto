package app.postauto.core

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okio.ByteString
import okio.FileSystem
import okio.HashingSink
import okio.Path
import okio.Source
import okio.blackholeSink
import okio.buffer
import okio.use
import kotlin.time.Instant

/** A release version: three numbers, compared numerically (0.10.0 > 0.9.0). */
data class SemVer(val major: Int, val minor: Int, val patch: Int) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int =
        compareValuesBy(this, other, SemVer::major, SemVer::minor, SemVer::patch)

    override fun toString() = "$major.$minor.$patch"

    companion object {
        /**
         * "v0.5.0" or "0.5.0". Anything else is refused (null): suffixes such as "-rc1", missing or extra parts,
         * signs, letters, numbers too large for an Int.
         */
        fun parse(s: String): SemVer? {
            val parts = s.trim().removePrefix("v").removePrefix("V").split('.')
            if (parts.size != 3) return null
            val n = parts.map { p -> p.takeIf { it.isNotEmpty() && it.length <= 9 && it.all(Char::isDigit) }?.toInt() ?: return null }
            return SemVer(n[0], n[1], n[2])
        }
    }
}

/** A newer release on GitHub with an installable APK. [version] is the plain version ("0.5.0", no "v"). */
data class UpdateInfo(
    val version: String,
    val apkName: String,
    val apkUrl: String,
    val apkSize: Long,
    /** The release's SHA256SUMS asset; null when the release has none (the update is then refused before install). */
    val sumsUrl: String?,
    val releasePageUrl: String,
    val publishedAt: Instant?,
) {
    fun toJson(): JsonObject = JsonObject(
        buildMap {
            put("version", JsonPrimitive(version))
            put("apkName", JsonPrimitive(apkName))
            put("apkUrl", JsonPrimitive(apkUrl))
            put("apkSize", JsonPrimitive(apkSize))
            sumsUrl?.let { put("sumsUrl", JsonPrimitive(it)) }
            put("releasePageUrl", JsonPrimitive(releasePageUrl))
            publishedAt?.let { put("publishedAt", JsonPrimitive(it.toString())) }
        },
    )

    companion object {
        fun fromJson(o: JsonObject): UpdateInfo? = runCatching {
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            UpdateInfo(
                s("version")!!, s("apkName")!!, s("apkUrl")!!, (o["apkSize"] as JsonPrimitive).longOrNull!!,
                s("sumsUrl"), s("releasePageUrl")!!, s("publishedAt")?.let(Instant::parse),
            )
        }.getOrNull()
    }
}

/** Result of asking GitHub for the latest release. */
sealed interface UpdateCheck {
    data class Available(val info: UpdateInfo) : UpdateCheck
    data object UpToDate : UpdateCheck
    data class Failed(val reason: Reason, val detail: String) : UpdateCheck

    enum class Reason { NETWORK, SERVER, INVALID }
}

/** The APK asset name of a release: `postauto-<version>.apk`. */
fun apkAssetName(version: SemVer) = "postauto-$version.apk"

const val SHA256SUMS = "SHA256SUMS"

/**
 * Reads GitHub's "latest release" answer: [UpdateCheck.Available] if its tag is a newer version than [current] and it
 * has the APK asset `postauto-<version>.apk`; [UpdateCheck.UpToDate] if not newer or without that APK. Never throws.
 */
fun parseLatestRelease(json: String, current: SemVer): UpdateCheck = try {
    val o = Json.parseToJsonElement(json).jsonObject
    fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val tag = o.str("tag_name") ?: throw IllegalArgumentException("no tag_name")
    val version = SemVer.parse(tag)
    when {
        // /releases/latest already leaves out drafts and pre-releases; this is belt and braces.
        o["draft"] == JsonPrimitive(true) || o["prerelease"] == JsonPrimitive(true) -> UpdateCheck.UpToDate
        version == null -> UpdateCheck.Failed(UpdateCheck.Reason.INVALID, "tag $tag is not a version")
        version <= current -> UpdateCheck.UpToDate
        else -> {
            val assets = (o["assets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val apkName = apkAssetName(version)
            val apk = assets.firstOrNull { it.str("name") == apkName && it.str("state").let { s -> s == null || s == "uploaded" } }
            val apkUrl = apk?.str("browser_download_url")
            val size = (apk?.get("size") as? JsonPrimitive)?.longOrNull
            if (apkUrl == null || size == null || size <= 0) {
                UpdateCheck.UpToDate
            } else {
                UpdateCheck.Available(
                    UpdateInfo(
                        version = version.toString(),
                        apkName = apkName,
                        apkUrl = apkUrl,
                        apkSize = size,
                        sumsUrl = assets.firstOrNull { it.str("name") == SHA256SUMS }?.str("browser_download_url"),
                        releasePageUrl = o.str("html_url") ?: "https://github.com/$UPDATE_REPO/releases/tag/$tag",
                        publishedAt = o.str("published_at")?.let { runCatching { Instant.parse(it) }.getOrNull() },
                    ),
                )
            }
        }
    }
} catch (e: Exception) {
    UpdateCheck.Failed(UpdateCheck.Reason.INVALID, e.message ?: e::class.simpleName.orEmpty())
}

/**
 * The lower-case SHA-256 for [fileName] in a `sha256sum` listing ("<64 hex>  <name>", or "<hex> *<name>" in binary
 * mode); null if the file is not listed exactly or its hash is malformed.
 */
fun sha256SumFor(sums: String, fileName: String): String? = sums.lineSequence().firstNotNullOfOrNull { raw ->
    val line = raw.trimEnd('\r')
    val m = SUM_LINE.matchEntire(line) ?: return@firstNotNullOfOrNull null
    m.groupValues[1].lowercase().takeIf { m.groupValues[2] == fileName }
}

private val SUM_LINE = Regex("""([0-9a-fA-F]{64}) [ *](.+)""")

/** SHA-256 of everything [source] yields, streamed (constant memory). Closes [source]. */
fun sha256(source: Source): ByteString {
    val hashing = HashingSink.sha256(blackholeSink())
    hashing.buffer().use { out -> source.use { out.writeAll(it) } }
    return hashing.hash
}

/** Whether the file at [path] has the SHA-256 [expectedHex] (case-insensitive). False if it cannot be read. */
fun sha256Matches(fs: FileSystem, path: Path, expectedHex: String): Boolean =
    runCatching { sha256(fs.source(path)).hex() == expectedHex.lowercase() }.getOrDefault(false)

const val UPDATE_REPO = "13/postauto"

/** Asks GitHub for the latest release (one small JSON request) and downloads its files. */
class UpdateChecker(
    private val http: HttpClient,
    private val apiUrl: String = "https://api.github.com/repos/$UPDATE_REPO/releases/latest",
) {
    suspend fun check(current: SemVer): UpdateCheck = try {
        http.prepareGet(apiUrl) {
            header(HttpHeaders.Accept, "application/vnd.github+json")
            header("X-GitHub-Api-Version", "2022-11-28")
        }.execute { res ->
            when {
                // No release yet (404) is "nothing newer", not an error.
                res.status == HttpStatusCode.NotFound -> UpdateCheck.UpToDate
                res.status != HttpStatusCode.OK -> UpdateCheck.Failed(UpdateCheck.Reason.SERVER, "HTTP ${res.status.value}")
                else -> parseLatestRelease(res.boundedText(), current)
            }
        }.also { r ->
            when (r) {
                is UpdateCheck.Available -> Log.i(TAG, "update ${r.info.version} available (${r.info.apkSize} bytes)")
                UpdateCheck.UpToDate -> Log.i(TAG, "up to date ($current)")
                is UpdateCheck.Failed -> Log.w(TAG, "check failed: ${r.reason} ${r.detail}")
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "check failed: ${e::class.simpleName}: ${e.message}")
        UpdateCheck.Failed(UpdateCheck.Reason.NETWORK, e.message ?: e::class.simpleName.orEmpty())
    }

    /** The release's SHA256SUMS file as text (a few hundred bytes). Throws on any failure. */
    suspend fun sums(url: String): String = http.prepareGet(url).execute { res ->
        if (res.status != HttpStatusCode.OK) throw IOException("SHA256SUMS: HTTP ${res.status.value}")
        res.boundedText()
    }

    /**
     * Downloads [url] into [target] (replaced), reporting bytes so far through [onProgress]. Fails with an IOException
     * on an HTTP error, a stall, or a size other than [expectedSize]; the partial file is deleted then. Cancelling the
     * coroutine stops it (the caller deletes the partial file).
     */
    suspend fun download(url: String, target: Path, expectedSize: Long, fs: FileSystem = FileSystem.SYSTEM, onProgress: (Long) -> Unit) {
        try {
            http.prepareGet(url) {
                timeout {
                    // ~21 MB on a slow link outlasts the shared 20 s deadline; the stall guard bounds a hung one.
                    requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                    connectTimeoutMillis = 15_000
                    socketTimeoutMillis = 60_000
                }
            }.execute { res ->
                if (res.status != HttpStatusCode.OK) throw IOException("HTTP ${res.status.value}")
                res.contentLength()?.let { if (it != expectedSize) throw IOException("size $it, expected $expectedSize") }
                val channel = res.bodyAsChannel()
                var done = 0L
                fs.sink(target).buffer().use { out ->
                    val buf = ByteArray(1 shl 16)
                    var lastReport = -1L
                    while (true) {
                        val n = withTimeoutOrNull(60_000) { channel.readAvailable(buf, 0, buf.size) } ?: throw IOException("download stalled")
                        if (n < 0) break
                        if (n == 0) continue
                        done += n
                        if (done > expectedSize) throw IOException("more than $expectedSize bytes")
                        out.write(buf, 0, n)
                        if (done - lastReport >= 256 * 1024) {
                            lastReport = done
                            onProgress(done)
                        }
                    }
                }
                if (done != expectedSize) throw IOException("incomplete: $done of $expectedSize bytes")
                onProgress(done)
            }
        } catch (e: Exception) {
            if (e !is CancellationException) runCatching { fs.delete(target) }
            throw e
        }
    }

    private companion object {
        const val TAG = "update"
    }
}

