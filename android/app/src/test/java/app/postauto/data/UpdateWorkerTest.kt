package app.postauto.data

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
}
