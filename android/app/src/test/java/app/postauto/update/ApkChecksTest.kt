package app.postauto.update

import app.postauto.data.UpdateFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ApkChecksTest {
    private val releaseCert = byteArrayOf(0x30, 0x82.toByte(), 1, 2, 3)
    private val debugCert = byteArrayOf(0x30, 0x82.toByte(), 9, 9, 9)
    private val installed = PackageFacts("app.postauto", 4, certDigests(listOf(releaseCert)))
    private fun candidate(pkg: String = "app.postauto", code: Long = 5, certs: List<ByteArray> = listOf(releaseCert)) =
        PackageFacts(pkg, code, certDigests(certs))

    @Test
    fun `certificate digests are SHA-256 hex`() {
        // sha256 of the empty input.
        assertEquals(setOf("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"), certDigests(listOf(ByteArray(0))))
        assertEquals(certDigests(listOf(releaseCert.copyOf())), certDigests(listOf(releaseCert)), "by content, not identity")
    }

    @Test
    fun `a newer build of the same app with the same key passes`() {
        assertNull(checkCandidate(installed, candidate()))
    }

    @Test
    fun `each mismatch has its own reason`() {
        assertEquals(UpdateFailure.NOT_AN_APK, checkCandidate(installed, null))
        assertEquals(UpdateFailure.WRONG_PACKAGE, checkCandidate(installed, candidate(pkg = "app.postauto.debug")))
        assertEquals(UpdateFailure.NOT_NEWER, checkCandidate(installed, candidate(code = 4)))
        assertEquals(UpdateFailure.NOT_NEWER, checkCandidate(installed, candidate(code = 3)))
        assertEquals(UpdateFailure.WRONG_SIGNATURE, checkCandidate(installed, candidate(certs = listOf(debugCert))))
    }

    @Test
    fun `signers must match exactly`() {
        assertEquals(UpdateFailure.WRONG_SIGNATURE, checkCandidate(installed, candidate(certs = emptyList())), "unsigned")
        assertEquals(UpdateFailure.WRONG_SIGNATURE, checkCandidate(installed, candidate(certs = listOf(releaseCert, debugCert))), "an extra signer")
        assertEquals(UpdateFailure.WRONG_SIGNATURE, checkCandidate(installed.copy(signers = emptySet()), candidate(certs = emptyList())), "unknown installed signers never match")
    }
}
