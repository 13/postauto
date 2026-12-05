package app.postauto.widget

import app.postauto.data.WIDGET_LOAD_TIMEOUT_MS
import kotlin.test.Test
import kotlin.test.assertTrue

/** A load still running inside its budget must never be taken for one that died with its process. */
class WidgetLoadTimeoutTest {
    @Test
    fun loadBudgetEndsBeforeALoadCountsAsDead() {
        assertTrue(WIDGET_LOAD_TIMEOUT_MS < WidgetKeys.LOADING_TIMEOUT_MS)
    }
}
