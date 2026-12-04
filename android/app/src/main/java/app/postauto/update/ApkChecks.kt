package app.postauto.update

import app.postauto.data.UpdateFailure
import java.security.MessageDigest

/** What the update check compares between the installed app and a downloaded APK. */
data class PackageFacts(
    val packageName: String,
    val versionCode: Long,
    /** SHA-256 (hex) of each current signing certificate; empty = unknown. */
    val signers: Set<String>,
)

/** SHA-256 (lower-case hex) of each DER-encoded certificate. */
fun certDigests(certs: List<ByteArray>): Set<String> =
    certs.mapTo(mutableSetOf()) { c -> MessageDigest.getInstance("SHA-256").digest(c).joinToString("") { "%02x".format(it) } }

/**
 * Whether [candidate] (null: Android could not read the APK) may replace [installed]: same package, higher versionCode,
 * and exactly the same signing certificates (a key rotation is not supported; releases keep the one release key).
 */
fun checkCandidate(installed: PackageFacts, candidate: PackageFacts?): UpdateFailure? = when {
    candidate == null -> UpdateFailure.NOT_AN_APK
    candidate.packageName != installed.packageName -> UpdateFailure.WRONG_PACKAGE
    candidate.versionCode <= installed.versionCode -> UpdateFailure.NOT_NEWER
    installed.signers.isEmpty() || candidate.signers != installed.signers -> UpdateFailure.WRONG_SIGNATURE
    else -> null
}
