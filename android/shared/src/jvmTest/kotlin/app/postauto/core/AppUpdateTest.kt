package app.postauto.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.UserAgent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class AppUpdateTest {
    private val fixture = javaClass.getResource("/github/release_latest.json")!!.readText()

    /** The real 0.4.0 answer, re-tagged as [tag] with its assets renamed to match. */
    private fun release(tag: String, apk: String? = "postauto-${tag.removePrefix("v")}.apk", sums: Boolean = true): String {
        val o = Json.parseToJsonElement(fixture).jsonObject
        val assets = o["assets"]!! as kotlinx.serialization.json.JsonArray
        val renamed = assets.mapNotNull { a ->
            val m = a.jsonObject.toMutableMap()
            when ((m["name"] as JsonPrimitive).content) {
                "postauto-0.4.0.apk" -> apk?.let { m["name"] = JsonPrimitive(it); m["browser_download_url"] = JsonPrimitive("https://dl/$it") } ?: return@mapNotNull null
                "SHA256SUMS" -> if (!sums) return@mapNotNull null
            }
            JsonObject(m)
        }
        return JsonObject(o + mapOf("tag_name" to JsonPrimitive(tag), "assets" to kotlinx.serialization.json.JsonArray(renamed))).toString()
    }

    private fun v(s: String) = SemVer.parse(s)!!

    @Test fun semverParsesTagsAndRejectsGarbage() {
        assertEquals(SemVer(0, 5, 0), SemVer.parse("v0.5.0"))
        assertEquals(SemVer(0, 5, 0), SemVer.parse("0.5.0"))
        assertEquals(SemVer(1, 22, 333), SemVer.parse(" V1.22.333 "))
        for (bad in listOf("", "v", "0.5", "0.5.0.1", "0.5.0-rc1", "0.5.x", "v-1.0.0", "+1.0.0", "1..0", "latest", "99999999999.0.0", "0.5.0 beta")) {
            assertNull(SemVer.parse(bad), bad)
        }
    }

    @Test fun semverComparesNumerically() {
        assertTrue(v("0.10.0") > v("0.9.0"))
        assertTrue(v("0.4.10") > v("0.4.9"))
        assertTrue(v("1.0.0") > v("0.99.99"))
        assertEquals(0, v("v0.4.0").compareTo(v("0.4.0")))
        assertFalse(v("0.4.0") > v("0.4.0"))
    }

    @Test fun realReleaseIsNotNewerThanItself() {
        assertEquals(UpdateCheck.UpToDate, parseLatestRelease(fixture, v("0.4.0")))
        assertEquals(UpdateCheck.UpToDate, parseLatestRelease(fixture, v("0.10.0")))
    }

    @Test fun realReleaseIsAnUpdateForAnOlderVersion() {
        val info = assertIs<UpdateCheck.Available>(parseLatestRelease(fixture, v("0.3.0"))).info
        assertEquals(
            UpdateInfo(
                version = "0.4.0",
                apkName = "postauto-0.4.0.apk",
                apkUrl = "https://github.com/13/postauto/releases/download/v0.4.0/postauto-0.4.0.apk",
                apkSize = 3297491,
                sumsUrl = "https://github.com/13/postauto/releases/download/v0.4.0/SHA256SUMS",
                releasePageUrl = "https://github.com/13/postauto/releases/tag/v0.4.0",
                publishedAt = Instant.parse("2026-12-03T05:04:56Z"),
            ),
            info,
        )
    }

    @Test fun assetSelectionNeedsTheExactApkName() {
        val info = assertIs<UpdateCheck.Available>(parseLatestRelease(release("v0.5.0"), v("0.4.0"))).info
        assertEquals("postauto-0.5.0.apk", info.apkName)
        assertEquals("https://dl/postauto-0.5.0.apk", info.apkUrl)
        assertEquals("0.5.0", info.version)
        // A tag without "v" works the same.
        assertIs<UpdateCheck.Available>(parseLatestRelease(release("0.5.0"), v("0.4.0")))
        // Only the .aab, or an APK of another version or name: nothing to install.
        assertEquals(UpdateCheck.UpToDate, parseLatestRelease(release("v0.5.0", apk = null), v("0.4.0")))
        assertEquals(UpdateCheck.UpToDate, parseLatestRelease(release("v0.5.0", apk = "postauto-0.4.0.apk"), v("0.4.0")))
        assertEquals(UpdateCheck.UpToDate, parseLatestRelease(release("v0.5.0", apk = "postauto-0.5.0-debug.apk"), v("0.4.0")))
        assertEquals(UpdateCheck.UpToDate, parseLatestRelease(release("v0.5.0", apk = "app-release.apk"), v("0.4.0")))
        // Without SHA256SUMS it is still offered; the download refuses it before fetching the APK.
        assertNull(assertIs<UpdateCheck.Available>(parseLatestRelease(release("v0.5.0", sums = false), v("0.4.0"))).info.sumsUrl)
    }

    @Test fun garbageTagOrBodyFailsWithoutThrowing() {
        assertIs<UpdateCheck.Failed>(parseLatestRelease(release("nightly"), v("0.4.0")))
        assertIs<UpdateCheck.Failed>(parseLatestRelease(release("v0.5.0-rc1"), v("0.4.0")))
        assertIs<UpdateCheck.Failed>(parseLatestRelease("<html>rate limited</html>", v("0.4.0")))
        assertIs<UpdateCheck.Failed>(parseLatestRelease("""{"message":"Not Found"}""", v("0.4.0")))
        assertIs<UpdateCheck.Failed>(parseLatestRelease("[]", v("0.4.0")))
    }

    @Test fun draftsAndPrereleasesAreIgnored() {
        val o = Json.parseToJsonElement(release("v0.5.0")).jsonObject
        assertEquals(UpdateCheck.UpToDate, parseLatestRelease(JsonObject(o + ("prerelease" to JsonPrimitive(true))).toString(), v("0.4.0")))
        assertEquals(UpdateCheck.UpToDate, parseLatestRelease(JsonObject(o + ("draft" to JsonPrimitive(true))).toString(), v("0.4.0")))
    }

    @Test fun updateInfoSurvivesJson() {
        val info = assertIs<UpdateCheck.Available>(parseLatestRelease(fixture, v("0.3.0"))).info
        assertEquals(info, UpdateInfo.fromJson(info.toJson()))
        assertEquals(info.copy(sumsUrl = null, publishedAt = null), UpdateInfo.fromJson(info.copy(sumsUrl = null, publishedAt = null).toJson()))
        assertNull(UpdateInfo.fromJson(JsonObject(mapOf("version" to JsonPrimitive("0.5.0")))))
    }

    private val realSums = """
        4569486f20b91ade254a712d54204046b9bf04fa8446b0028f8bf35c8a6bc048  postauto-0.4.0.apk
        738e17804a29cf472bfea586286fb5e6b69d685f798fa934e6839c9625b7ec17  postauto-0.4.0.aab
        4f4ed113bd1fb016162619a9d91f17a6b7b9a46d2da4b979b45857b7aa624c9b  sta.py
    """.trimIndent() + "\n"

    @Test fun sha256SumsFindsTheExactFile() {
        assertEquals("4569486f20b91ade254a712d54204046b9bf04fa8446b0028f8bf35c8a6bc048", sha256SumFor(realSums, "postauto-0.4.0.apk"))
        assertEquals("738e17804a29cf472bfea586286fb5e6b69d685f798fa934e6839c9625b7ec17", sha256SumFor(realSums, "postauto-0.4.0.aab"))
        assertNull(sha256SumFor(realSums, "postauto-0.5.0.apk"))
        assertNull(sha256SumFor(realSums, "postauto-0.4.0"))
        assertNull(sha256SumFor(realSums, "apk"))
        // Binary-mode marker, CRLF and upper case.
        assertEquals("ab".repeat(32), sha256SumFor("${"AB".repeat(32)} *postauto-0.5.0.apk\r\n", "postauto-0.5.0.apk"))
        // Malformed hashes: too short, too long, not hex, one space only before a name that isn't "*…".
        assertNull(sha256SumFor("${"a".repeat(63)}  x.apk", "x.apk"))
        assertNull(sha256SumFor("${"a".repeat(65)}  x.apk", "x.apk"))
        assertNull(sha256SumFor("${"g".repeat(64)}  x.apk", "x.apk"))
        assertNull(sha256SumFor("", "x.apk"))
    }

    @Test fun sha256StreamsAndMatches() {
        // sha256("abc") from FIPS 180-2.
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256(Buffer().writeUtf8("abc")).hex())
        val big = ByteArray(3 * 1024 * 1024 + 17) { (it * 31).toByte() }
        assertEquals(okio.ByteString.of(*big).sha256(), sha256(Buffer().write(big)))
        val fs = FakeFileSystem()
        val p = "/u/a.apk".toPath()
        fs.createDirectories(p.parent!!)
        fs.write(p) { write(big) }
        val hex = okio.ByteString.of(*big).sha256().hex()
        assertTrue(sha256Matches(fs, p, hex))
        assertTrue(sha256Matches(fs, p, hex.uppercase()))
        assertFalse(sha256Matches(fs, p, "abc".encodeUtf8().sha256().hex()))
        assertFalse(sha256Matches(fs, "/u/missing.apk".toPath(), hex))
    }

    @Test fun checkerAsksGitHubPolitely() = runBlocking {
        val seen = mutableListOf<io.ktor.client.request.HttpRequestData>()
        val http = HttpClient(MockEngine { req ->
            seen += req
            respond(release("v0.5.0"), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }) { install(UserAgent) { agent = USER_AGENT } }
        val r = UpdateChecker(http).check(v("0.4.0"))
        assertEquals("0.5.0", assertIs<UpdateCheck.Available>(r).info.version)
        val req = seen.single()
        assertEquals("https://api.github.com/repos/13/postauto/releases/latest", req.url.toString())
        assertEquals("application/vnd.github+json", req.headers[HttpHeaders.Accept])
        assertEquals("2022-11-28", req.headers["X-GitHub-Api-Version"])
        assertEquals(listOf(USER_AGENT), req.headers.getAll(HttpHeaders.UserAgent))
    }

    @Test fun checkerNeverThrows() = runBlocking {
        fun checker(engine: MockEngine) = UpdateChecker(HttpClient(engine))
        assertEquals(UpdateCheck.UpToDate, checker(MockEngine { respondError(HttpStatusCode.NotFound) }).check(v("0.4.0")))
        assertEquals(UpdateCheck.Reason.SERVER, assertIs<UpdateCheck.Failed>(checker(MockEngine { respondError(HttpStatusCode.Forbidden) }).check(v("0.4.0"))).reason)
        assertEquals(UpdateCheck.Reason.NETWORK, assertIs<UpdateCheck.Failed>(checker(MockEngine { throw java.io.IOException("no route") }).check(v("0.4.0"))).reason)
        assertEquals(UpdateCheck.Reason.INVALID, assertIs<UpdateCheck.Failed>(checker(MockEngine { respond("{") }).check(v("0.4.0"))).reason)
    }

    @Test fun downloadChecksTheSize() = runBlocking {
        val fs = FakeFileSystem()
        fs.createDirectories("/u".toPath())
        val body = ByteArray(1000) { it.toByte() }
        val checker = UpdateChecker(HttpClient(MockEngine { respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "1000")) }))
        var last = 0L
        checker.download("https://dl/a.apk", "/u/a.apk".toPath(), 1000, fs) { last = it }
        assertEquals(1000, last)
        assertEquals(okio.ByteString.of(*body), fs.read("/u/a.apk".toPath()) { readByteString() })
        assertFailsWith<kotlinx.io.IOException> { checker.download("https://dl/a.apk", "/u/b.apk".toPath(), 999, fs) {} }
        assertFalse(fs.exists("/u/b.apk".toPath()), "a failed download leaves no file")
    }
}
