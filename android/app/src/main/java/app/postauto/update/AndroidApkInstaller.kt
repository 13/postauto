package app.postauto.update

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import app.postauto.core.Log
import app.postauto.core.UpdateInfo
import app.postauto.data.ApkInstaller
import app.postauto.data.UpdateFailure
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import okio.Path
import java.io.File

/** Package checks and the PackageInstaller session for the in-app update. */
class AndroidApkInstaller(private val context: Context) : ApkInstaller {
    private val pm get() = context.packageManager

    override fun verify(apk: Path): UpdateFailure? {
        val installed = facts(installedInfo()) ?: return UpdateFailure.WRONG_SIGNATURE
        val candidate = archiveInfo(apk.toString())?.let(::facts)
        val failure = checkCandidate(installed, candidate)
        Log.i(TAG, "package check: ${candidate?.packageName} ${candidate?.versionCode} → ${failure ?: "ok"}")
        return failure
    }

    private fun facts(p: PackageInfo?): PackageFacts? = p?.let {
        PackageFacts(it.packageName, PackageInfoCompat.getLongVersionCode(it), certDigests(signers(it)))
    }

    /**
     * The current signing certificates: the signing info on API 28+ (without past certificates of a key rotation),
     * else, or if an archive comes back without it, the legacy signatures (also the current signers).
     */
    @Suppress("DEPRECATION")
    private fun signers(p: PackageInfo): List<ByteArray> {
        val current = if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else null
        return (current ?: p.signatures).orEmpty().map { it.toByteArray() }
    }

    @Suppress("DEPRECATION")
    private val signatureFlag =
        PackageManager.GET_SIGNATURES or (if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else 0)

    // The certificates are compared as a whole with the installed app's, never trusted one by one.
    @SuppressLint("PackageManagerGetSignatures")
    private fun installedInfo(): PackageInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(signatureFlag.toLong()))
        } else {
            @Suppress("DEPRECATION") pm.getPackageInfo(context.packageName, signatureFlag)
        }
    }.getOrNull()

    @SuppressLint("PackageManagerGetSignatures")
    private fun archiveInfo(path: String): PackageInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(signatureFlag.toLong()))
        } else {
            @Suppress("DEPRECATION") pm.getPackageArchiveInfo(path, signatureFlag)
        }
    }.getOrNull()

    override suspend fun install(info: UpdateInfo, apk: Path) {
        val file = File(apk.toString())
        val installer = pm.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            // Skips the prompt only where postauto is the installer of record (it never is for a sideloaded APK
            // installed through the browser or a file manager); harmless otherwise.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out, 1 shl 16) }
                    session.fsync(out)
                }
                val result = Intent(context, InstallResultReceiver::class.java).setPackage(context.packageName)
                // Mutable: the installer adds the status extras.
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                session.commit(PendingIntent.getBroadcast(context, id, result, flags).intentSender)
            }
            Log.i(TAG, "session $id committed for ${info.version}")
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    companion object {
        private const val TAG = "update"

        private val _confirmation = MutableStateFlow<Intent?>(null)

        /** The system's "Do you want to update this app?" screen, waiting for the app to be in the foreground. */
        val confirmation: StateFlow<Intent?> = _confirmation.asStateFlow()

        fun requestConfirmation(intent: Intent) {
            _confirmation.value = intent
        }

        /** Takes the pending confirmation (null if another caller already did). */
        fun takeConfirmation(): Intent? = _confirmation.getAndUpdate { null }
    }
}
