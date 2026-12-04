package app.postauto.data

import app.postauto.core.UpdateChecker
import app.postauto.core.UpdateInfo
import com.russhwolf.settings.MapSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.toByteString
import okio.Path
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class UpdaterTest {
    private val t0 = Instant.parse("2026-12-04T08:00:00Z")

    @Test fun autoCheckAtMostDaily() {
        assertTrue(autoCheckDue(enabled = true, online = true, last = null, now = t0))
        assertFalse(autoCheckDue(enabled = true, online = true, last = t0 - 23.hours, now = t0))
        assertTrue(autoCheckDue(enabled = true, online = true, last = t0 - 24.hours, now = t0))
        assertFalse(autoCheckDue(enabled = false, online = true, last = null, now = t0), "switched off")
        assertFalse(autoCheckDue(enabled = true, online = false, last = null, now = t0), "offline")
        assertTrue(autoCheckDue(enabled = true, online = true, last = t0 + 2.hours, now = t0), "clock set back")
    }

    @Test fun bannerUntilDismissedForThatVersion() {
        assertTrue(showUpdateBanner("0.5.0", null))
        assertFalse(showUpdateBanner("0.5.0", "0.5.0"))
        assertTrue(showUpdateBanner("0.5.1", "0.5.0"), "a newer version shows again")
        assertTrue(showUpdateBanner("0.10.0", "0.9.0"))
        assertFalse(showUpdateBanner("0.4.0", "0.5.0"))
        assertTrue(showUpdateBanner("0.5.0", "garbage"))
        assertFalse(showUpdateBanner("garbage", null))
    }

    // --- the state machine, over a mock GitHub ---

    private val apk = ByteArray(5000) { (it * 7).toByte() }
    private val apkHash = apk.toByteString().sha256().hex()
    private var sums = "$apkHash  postauto-0.5.0.apk\n"
    private var apkBody = apk
    private var requests = 0
    private val release = """{"tag_name":"v0.5.0","html_url":"https://gh/rel","published_at":"2026-12-05T10:00:00Z","assets":[
        {"name":"postauto-0.5.0.apk","size":5000,"state":"uploaded","browser_download_url":"https://dl/postauto-0.5.0.apk"},
        {"name":"SHA256SUMS","size":84,"state":"uploaded","browser_download_url":"https://dl/SHA256SUMS"}]}"""
    private var releaseBody = release
    private var failApi = false
    private val http = HttpClient(MockEngine { req ->
        requests++
        when (req.url.toString()) {
            "https://api/latest" -> if (failApi) respondError(HttpStatusCode.ServiceUnavailable) else respond(releaseBody)
            "https://dl/SHA256SUMS" -> respond(sums)
            "https://dl/postauto-0.5.0.apk" -> respond(apkBody, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, apkBody.size.toString()))
            else -> respondError(HttpStatusCode.NotFound)
        }
    })

    private val fs = FakeFileSystem()
    private val dir = "/cache/updates".toPath()
    private val settings = MapSettings()
    private val prefs = Prefs(settings)
    private var online = true
    private var now = t0
    private val scope = CoroutineScope(SupervisorJob())

    private inner class FakeInstaller : ApkInstaller {
        var verdict: UpdateFailure? = null
        val installed = mutableListOf<Path>()
        override fun verify(apk: Path) = verdict
        override suspend fun install(info: UpdateInfo, apk: Path) {
            assertTrue(fs.exists(apk))
            installed += apk
        }
    }

    private val installer = FakeInstaller()
    private fun updater(version: String = "0.4.0") =
        Updater(prefs, UpdateChecker(http, "https://api/latest"), version, { online }, dir, installer, scope, fs, { now })

    private fun <T> await(u: Updater, what: (UpdateState) -> T?): T = runBlocking {
        withTimeout(20_000) { what(u.state.first { what(it) != null })!! }
    }

    private fun banner(u: Updater, what: (UpdateInfo?) -> Boolean): UpdateInfo? = runBlocking {
        withTimeout(20_000) { u.banner.first(what) }
    }

    private fun eventually(cond: () -> Boolean) = runBlocking {
        withTimeout(20_000) { while (!cond()) kotlinx.coroutines.delay(5) }
    }

    @AfterEach fun stop() = scope.cancel()

    @Test fun checkThenDownloadVerifyAndInstall() {
        fs.createDirectories(dir)
        fs.write(dir / "postauto-0.4.9.apk") { writeUtf8("stale") }
        val u = updater()
        u.autoCheckIfDue()
        val info = await(u) { (it as? UpdateState.Available)?.info }
        assertEquals("0.5.0", info.version)
        assertEquals(now, prefs.lastUpdateCheck)
        assertEquals(info, banner(u) { it != null })

        u.download()
        val s = await(u) { it as? UpdateState.Installing }
        eventually { installer.installed.isNotEmpty() }
        assertEquals(listOf(dir / "postauto-0.5.0.apk"), installer.installed)
        assertEquals(listOf(dir / "postauto-0.5.0.apk"), fs.list(dir), "stale APKs are gone")

        // The user cancels the system prompt: offered again, without downloading again.
        u.installResult(aborted = true, failure = null)
        assertIs<UpdateState.ReadyToInstall>(u.state.value)
        u.install()
        eventually { installer.installed.size == 2 }
        assertEquals(s.apk, installer.installed.last())

        u.installResult(aborted = false, failure = UpdateFailure.INSTALL_FAILED, detail = "INSTALL_FAILED_INSUFFICIENT_STORAGE")
        assertEquals(UpdateFailure.INSTALL_FAILED, (u.state.value as UpdateState.Failed).reason)
    }

    @Test fun autoCheckIsThrottledAndQuietOnFailure() {
        prefs.lastUpdateCheck = now - 2.hours
        val u = updater()
        u.autoCheckIfDue()
        assertEquals(0, requests)

        now += 23.hours
        failApi = true
        u.autoCheckIfDue()
        eventually { requests == 1 }
        Thread.sleep(100)
        assertEquals(UpdateState.Idle, u.state.value, "an automatic failure is not shown")
        assertEquals(t0 - 2.hours, prefs.lastUpdateCheck, "a failed check is not recorded")

        now += 30.minutes
        u.autoCheckIfDue()
        Thread.sleep(100)
        assertEquals(1, requests, "a failed attempt waits an hour")

        prefs.setAutoUpdateCheck(false)
        now += 2.hours
        u.autoCheckIfDue()
        Thread.sleep(100)
        assertEquals(1, requests, "switched off")
    }

    @Test fun manualCheckReportsUpToDateAndFailures() {
        val u = updater("0.5.0")
        u.checkNow()
        await(u) { it as? UpdateState.UpToDate }
        assertNull(prefs.knownUpdate)

        failApi = true
        u.checkNow()
        assertEquals(UpdateFailure.CHECK_FAILED, await(u) { it as? UpdateState.Failed }.reason)

        online = false
        u.checkNow()
        assertEquals(UpdateFailure.OFFLINE, (u.state.value as UpdateState.Failed).reason)
    }

    @Test fun knownUpdateSurvivesRestartUntilInstalled() {
        val first = updater()
        first.checkNow()
        await(first) { it as? UpdateState.Available }
        assertIs<UpdateState.Available>(updater().state.value, "restart within the day: still offered, no request")
        assertEquals(1, requests)
        assertEquals(UpdateState.Idle, updater("0.5.0").state.value, "after installing it")
        assertNull(prefs.knownUpdate)
    }

    @Test fun dismissedBannerComesBackForNewerVersion() {
        val u = updater()
        u.checkNow()
        val info = await(u) { (it as? UpdateState.Available)?.info }
        u.dismiss(info)
        banner(u) { it == null }
        assertIs<UpdateState.Available>(u.state.value, "still offered in About")

        releaseBody = release.replace("0.5.0", "0.6.0")
        u.checkNow()
        assertEquals("0.6.0", banner(u) { it?.version == "0.6.0" }?.version)
    }

    private fun downloadFails(): UpdateState.Failed {
        val u = updater()
        u.checkNow()
        await(u) { it as? UpdateState.Available }
        u.download()
        return await(u) { it as? UpdateState.Failed }
    }

    @Test fun checksumMismatchIsRefusedAndDeleted() {
        apkBody = apk.copyOf().also { it[100] = (it[100] + 1).toByte() }
        assertEquals(UpdateFailure.CHECKSUM_MISMATCH, downloadFails().reason)
        assertTrue(fs.list(dir).isEmpty())
        assertTrue(installer.installed.isEmpty())
    }

    @Test fun missingChecksumEntryIsRefusedBeforeDownloading() {
        sums = "$apkHash  postauto-0.4.0.apk\n"
        assertEquals(UpdateFailure.NO_CHECKSUM, downloadFails().reason)
        assertEquals(2, requests, "the check and SHA256SUMS, not the APK")
    }

    @Test fun missingSumsAssetIsRefused() {
        releaseBody = release.replace("\"SHA256SUMS\"", "\"README\"")
        assertEquals(UpdateFailure.NO_CHECKSUM, downloadFails().reason)
    }

    @Test fun packageCheckFailureIsRefusedAndDeleted() {
        installer.verdict = UpdateFailure.WRONG_SIGNATURE
        val f = downloadFails()
        assertEquals(UpdateFailure.WRONG_SIGNATURE, f.reason)
        assertEquals("0.5.0", f.info?.version, "retry is possible")
        assertTrue(fs.list(dir).isEmpty())
        assertTrue(installer.installed.isEmpty())
    }

    @Test fun truncatedDownloadFails() {
        apkBody = apk.copyOf(4000)
        assertEquals(UpdateFailure.DOWNLOAD_FAILED, downloadFails().reason)
    }

    @Test fun downloadOfflineFails() {
        val u = updater()
        u.checkNow()
        await(u) { it as? UpdateState.Available }
        online = false
        u.download()
        assertEquals(UpdateFailure.OFFLINE, (u.state.value as UpdateState.Failed).reason)
    }
}
