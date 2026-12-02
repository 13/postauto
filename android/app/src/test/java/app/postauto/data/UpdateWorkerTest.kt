package app.postauto.data

import androidx.work.WorkInfo
import app.postauto.core.FeedRejected
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UpdateWorkerTest {
    @Test
    fun `explicit downloads run in the foreground`() {
        assertTrue(shouldRunInForeground(force = true, attempt = 0))
        assertTrue(shouldRunInForeground(force = true, attempt = 2))
    }

    @Test
    fun `a retry means the previous run was stopped, so it runs in the foreground`() {
        assertTrue(shouldRunInForeground(force = false, attempt = 1))
    }

    @Test
    fun `a first automatic run stays in the background`() {
        assertFalse(shouldRunInForeground(force = false, attempt = 0))
    }

    @Test
    fun `only a system stop on API 31+ marks the download interrupted`() {
        val system = WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY
        assertTrue(shouldMarkInterrupted(31, system, otherUpdateRunning = false))
        assertFalse(shouldMarkInterrupted(31, WorkInfo.STOP_REASON_CANCELLED_BY_APP, false))
        assertFalse(shouldMarkInterrupted(30, null, false))
        assertFalse(shouldMarkInterrupted(30, system, false))
        assertFalse(shouldMarkInterrupted(31, null, false))
        assertFalse(shouldMarkInterrupted(35, system, otherUpdateRunning = true))
    }

    @Test
    fun `a rejected feed is never retried`() {
        assertFalse(shouldRetry(FeedRejected("stops.txt: missing column stop_id"), attempt = 0))
        // ShrinkRejected is internal to :shared; any FeedRejected subclass must take the same path.
        assertFalse(shouldRetry(object : FeedRejected("shrank") {}, attempt = 0))
    }

    @Test
    fun `a transient failure is retried three times`() {
        assertTrue(shouldRetry(IOException("HTTP 503"), attempt = 0))
        assertTrue(shouldRetry(IOException("download stalled"), attempt = 2))
        assertFalse(shouldRetry(IOException("HTTP 503"), attempt = 3))
    }
}
