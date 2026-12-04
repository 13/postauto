package app.postauto.data

import app.postauto.core.IO
import app.postauto.core.Log
import app.postauto.core.SemVer
import app.postauto.core.UpdateCheck
import app.postauto.core.UpdateChecker
import app.postauto.core.UpdateInfo
import app.postauto.core.sha256Matches
import app.postauto.core.sha256SumFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** Where the in-app update is. Android only; iOS never creates an [Updater]. */
sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val info: UpdateInfo) : UpdateState
    data class Downloading(val info: UpdateInfo, val bytes: Long) : UpdateState {
        val fraction: Float get() = if (info.apkSize > 0) (bytes.toFloat() / info.apkSize).coerceIn(0f, 1f) else 0f
    }
    data class Verifying(val info: UpdateInfo) : UpdateState
    /** Verified APK on disk; the system installer was not started yet or the user cancelled its prompt. */
    data class ReadyToInstall(val info: UpdateInfo, val apk: Path) : UpdateState
    /** Handed to the system installer (its confirmation prompt may be showing). */
    data class Installing(val info: UpdateInfo, val apk: Path) : UpdateState
    /** [info]: the update it was about, if known (retry downloads it again). */
    data class Failed(val reason: UpdateFailure, val info: UpdateInfo?, val detail: String = "") : UpdateState
}

enum class UpdateFailure {
    /** Manual check or download without a connection. */
    OFFLINE,
    /** GitHub could not be asked, or answered something unreadable. */
    CHECK_FAILED,
    DOWNLOAD_FAILED,
    /** No SHA256SUMS asset, or no line for the APK in it. */
    NO_CHECKSUM,
    CHECKSUM_MISMATCH,
    /** The file is not an APK Android can read. */
    NOT_AN_APK,
    WRONG_PACKAGE,
    /** Its versionCode is not higher than the installed one. */
    NOT_NEWER,
    /** Not signed with the installed app's key. */
    WRONG_SIGNATURE,
    /** "Install unknown apps" was not allowed for the app. */
    NO_PERMISSION,
    INSTALL_FAILED,
}

/** What only the platform can do with a downloaded APK. */
interface ApkInstaller {
    /** Package checks (name, versionCode, signing certificate); null = fine. Runs off the main thread. */
    fun verify(apk: Path): UpdateFailure?

    /** Hands [apk] to the system installer (blocking I/O); the result comes back through [Updater.installResult]. */
    suspend fun install(info: UpdateInfo, apk: Path)
}

/** At most one automatic check per [UPDATE_CHECK_INTERVAL]; a clock set back makes the next check due. */
fun autoCheckDue(enabled: Boolean, online: Boolean, last: Instant?, now: Instant): Boolean =
    enabled && online && (last == null || now < last || now - last >= UPDATE_CHECK_INTERVAL)

val UPDATE_CHECK_INTERVAL: Duration = 24.hours

/** The Home banner for [version] shows unless the user closed it for this version or a newer one. */
fun showUpdateBanner(version: String, dismissed: String?): Boolean {
    val v = SemVer.parse(version) ?: return false
    val d = dismissed?.let(SemVer::parse) ?: return true
    return v > d
}

/**
 * Self-update of the Android app from GitHub releases: checks (automatically at most daily, or on request), downloads
 * the APK after the user asks for it, verifies it against SHA256SUMS and the [installer]'s package checks, then
 * hands it to the system installer. Lives as long as the app ([scope]), so a download survives screen changes.
 */
class Updater(
    private val prefs: Prefs,
    private val checker: UpdateChecker,
    currentVersion: String,
    private val isOnline: () -> Boolean,
    /** Holds only update APKs: emptied on start and before each download. */
    private val dir: Path,
    private val installer: ApkInstaller,
    private val scope: CoroutineScope,
    private val fs: FileSystem = FileSystem.SYSTEM,
    private val now: () -> Instant = { Clock.System.now() },
) {
    private val current: SemVer? = SemVer.parse(currentVersion)

    private val _state = MutableStateFlow<UpdateState>(
        prefs.knownUpdate?.takeIf { isNewer(it) }?.let { UpdateState.Available(it) } ?: UpdateState.Idle,
    )
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    val autoCheck: StateFlow<Boolean> = prefs.autoUpdateCheck

    /** The update the Home banner offers, or null (none, or closed by the user). */
    val banner: StateFlow<UpdateInfo?> = combine(_state, prefs.dismissedUpdateVersion) { s, dismissed ->
        (s as? UpdateState.Available)?.info?.takeIf { showUpdateBanner(it.version, dismissed) }
    }.stateIn(scope, SharingStarted.Eagerly, null)

    private var job: Job? = null
    private var lastAutoAttempt: Instant? = null

    init {
        if (current == null) Log.w(TAG, "version $currentVersion is not x.y.z: no update checks")
        if (prefs.knownUpdate != null && _state.value == UpdateState.Idle) prefs.knownUpdate = null // installed meanwhile
    }

    /** Removes APKs left over from an earlier download or an installed update. */
    private val startupCleanup: Job = scope.launch(IO) { clearDir() }

    private fun isNewer(info: UpdateInfo): Boolean {
        val v = SemVer.parse(info.version) ?: return false
        return current != null && v > current
    }

    /** App start or return to the foreground: checks if enabled, online and the last check is a day old. */
    fun autoCheckIfDue() {
        val t = now()
        if (current == null || job?.isActive == true) return
        // A failed attempt is not stored, so it is retried, but not more than hourly within one run.
        if (lastAutoAttempt?.let { t - it < 1.hours && t >= it } == true) return
        if (!autoCheckDue(prefs.autoUpdateCheck.value, isOnline(), prefs.lastUpdateCheck, t)) return
        when (_state.value) {
            UpdateState.Idle, UpdateState.UpToDate, is UpdateState.Available, is UpdateState.Failed -> Unit
            else -> return // a download or install is under way
        }
        lastAutoAttempt = t
        check(manual = false)
    }

    /** "Check for updates": ignores the daily limit. */
    fun checkNow() {
        if (current == null || job?.isActive == true) return
        if (!isOnline()) {
            _state.value = UpdateState.Failed(UpdateFailure.OFFLINE, null)
            return
        }
        check(manual = true)
    }

    private fun check(manual: Boolean) {
        val version = current ?: return
        val before = _state.value
        if (manual) _state.value = UpdateState.Checking
        job = scope.launch {
            when (val r = checker.check(version)) {
                is UpdateCheck.Available -> {
                    prefs.lastUpdateCheck = now()
                    prefs.knownUpdate = r.info
                    _state.value = UpdateState.Available(r.info)
                }
                UpdateCheck.UpToDate -> {
                    prefs.lastUpdateCheck = now()
                    prefs.knownUpdate = null
                    _state.value = if (manual) UpdateState.UpToDate else UpdateState.Idle
                }
                // An automatic check fails quietly (it is in the log); a manual one says so.
                is UpdateCheck.Failed -> _state.value =
                    if (manual) UpdateState.Failed(UpdateFailure.CHECK_FAILED, null, r.detail) else before
            }
        }
    }

    fun setAutoCheck(on: Boolean) = prefs.setAutoUpdateCheck(on)

    /** Closes the Home banner for [info]'s version. */
    fun dismiss(info: UpdateInfo) = prefs.dismissUpdate(info.version)

    /** The update the current state is about, if any. */
    private fun UpdateState.info(): UpdateInfo? = when (this) {
        is UpdateState.Available -> info
        is UpdateState.Downloading -> info
        is UpdateState.Verifying -> info
        is UpdateState.ReadyToInstall -> info
        is UpdateState.Installing -> info
        is UpdateState.Failed -> info
        else -> null
    }

    /**
     * "Update" (or retry): fetches SHA256SUMS first, so a release without a checksum for the APK costs no APK
     * download; then the APK, its hash, the package checks, and the system installer.
     */
    fun download() {
        val info = _state.value.info() ?: return
        if (job?.isActive == true) return
        if (!isOnline()) {
            _state.value = UpdateState.Failed(UpdateFailure.OFFLINE, info)
            return
        }
        job = scope.launch {
            _state.value = UpdateState.Downloading(info, 0)
            val apk = dir / info.apkName
            try {
                startupCleanup.join()
                withContext(IO) {
                    clearDir()
                    fs.createDirectories(dir)
                }
                val sums = info.sumsUrl?.let { url ->
                    try {
                        checker.sums(url)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "SHA256SUMS download failed: ${e.message}")
                        return@launch fail(UpdateFailure.DOWNLOAD_FAILED, info, e.message.orEmpty())
                    }
                }
                val expected = sums?.let { sha256SumFor(it, info.apkName) }
                    ?: return@launch fail(UpdateFailure.NO_CHECKSUM, info)
                try {
                    checker.download(info.apkUrl, apk, info.apkSize, fs) { _state.value = UpdateState.Downloading(info, it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "download failed: ${e.message}")
                    return@launch fail(UpdateFailure.DOWNLOAD_FAILED, info, e.message.orEmpty())
                }
                _state.value = UpdateState.Verifying(info)
                val problem = withContext(IO) {
                    if (!sha256Matches(fs, apk, expected)) UpdateFailure.CHECKSUM_MISMATCH else installer.verify(apk)
                }
                if (problem != null) {
                    withContext(IO) { fs.delete(apk) }
                    return@launch fail(problem, info)
                }
                Log.i(TAG, "${info.apkName} verified")
                install(info, apk)
            } catch (e: CancellationException) {
                withContext(NonCancellable + IO) { runCatching { fs.delete(apk) } }
                Log.i(TAG, "download cancelled")
                _state.value = UpdateState.Available(info)
                throw e
            } catch (e: Exception) {
                // Storage and other surprises: never stuck in "downloading".
                withContext(IO) { runCatching { fs.delete(apk) } }
                fail(UpdateFailure.DOWNLOAD_FAILED, info, "${e::class.simpleName}: ${e.message}")
            }
        }
    }

    fun cancelDownload() {
        if (_state.value is UpdateState.Downloading) job?.cancel()
    }

    /** Starts the system installer for a verified APK (again, after the user cancelled its prompt). */
    fun install() {
        val s = _state.value as? UpdateState.ReadyToInstall ?: return
        if (job?.isActive == true) return
        job = scope.launch { install(s.info, s.apk) }
    }

    private suspend fun install(info: UpdateInfo, apk: Path) {
        _state.value = UpdateState.Installing(info, apk)
        try {
            withContext(IO) { installer.install(info, apk) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "install failed to start: ${e::class.simpleName}: ${e.message}")
            fail(UpdateFailure.INSTALL_FAILED, info, e.message.orEmpty())
        }
    }

    /**
     * From the system installer: [aborted] = the user declined (the APK stays, "Install" offers it again);
     * otherwise [failure] is null on success.
     */
    fun installResult(aborted: Boolean, failure: UpdateFailure?, detail: String = "") {
        val s = _state.value as? UpdateState.Installing ?: return
        when {
            aborted -> _state.value = UpdateState.ReadyToInstall(s.info, s.apk)
            failure != null -> fail(failure, s.info, detail)
            else -> Log.i(TAG, "installed ${s.info.version}") // normally the process is replaced first
        }
    }

    /** A failure found by the platform before the download (e.g. install permission refused). */
    fun fail(reason: UpdateFailure) = fail(reason, _state.value.info())

    private fun fail(reason: UpdateFailure, info: UpdateInfo?, detail: String = "") {
        Log.w(TAG, "update ${info?.version}: $reason $detail")
        _state.value = UpdateState.Failed(reason, info, detail)
    }

    private fun clearDir() {
        runCatching { if (fs.exists(dir)) fs.list(dir).forEach { fs.deleteRecursively(it) } }
            .onFailure { Log.w(TAG, "could not clear update folder: ${it.message}") }
    }

    private companion object {
        const val TAG = "update"
    }
}
