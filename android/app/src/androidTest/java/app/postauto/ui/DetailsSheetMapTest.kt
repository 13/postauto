package app.postauto.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.postauto.R
import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.StopTime
import app.postauto.core.nowLocal
import app.postauto.core.plusMinutes
import app.postauto.presentation.Details
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals

/**
 * The map dialog of the details sheet and the view model's map-rate polling must agree, also across an Activity
 * recreation (rotation): the view model lives on, the dialog's state is restored (or not) with the composition.
 */
@RunWith(AndroidJUnit4::class)
class DetailsSheetMapTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** Stands in for the view model's `mapOpen`: what [onMapOpened] and [onMapClosed] last said. */
    private var mapOpen = false
    private var opened = 0
    private var closed = 0

    private fun ride(): Details {
        val t = nowLocal().plusMinutes(10)
        val a = StopTime("it:1:1", "A", null, null, t, null, lat = 46.50, lon = 11.35)
        val b = StopTime("it:1:2", "B", t.plusMinutes(10), null, null, null, lat = 46.52, lon = 11.37)
        val leg = Leg("221", Mode.BUS, "B", a, b)
        return Details(leg, null, listOf(leg to listOf(a, b)), loading = false)
    }

    @Test fun recreationWithMapOpenStopsMapPolling() {
        val tester = StateRestorationTester(rule)
        val d = ride()
        tester.setContent {
            DetailsSheet(
                d, nowLocal(), live = false, onDismiss = {},
                onMapOpened = { mapOpen = true; opened++ },
                onMapClosed = { mapOpen = false; closed++ },
            )
        }
        val map = rule.activity.getString(R.string.map)
        rule.onNodeWithContentDescription(map).performClick()
        rule.onNodeWithText(map).assertIsDisplayed()
        assertEquals(true, mapOpen)

        tester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        val shown = rule.onAllNodesWithTextCount(map) > 0
        assertEquals(shown, mapOpen, "mapOpen must equal whether the dialog is visible (opened $opened, closed $closed)")
    }

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onAllNodesWithTextCount(text: String): Int =
        onAllNodesWithText(text).fetchSemanticsNodes().size
}
