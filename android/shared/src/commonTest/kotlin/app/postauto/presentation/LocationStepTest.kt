package app.postauto.presentation

import kotlin.test.Test
import kotlin.test.assertEquals

class LocationStepTest {
    @Test fun grantedLocates() = assertEquals(LocationStep.LOCATE, locationStep(granted = true, canAsk = false))

    @Test fun askableAsks() = assertEquals(LocationStep.ASK, locationStep(granted = false, canAsk = true))

    /** Android after "don't ask again", iOS after any denial: only the system settings can allow it. */
    @Test fun blockedOpensSettings() = assertEquals(LocationStep.OPEN_SETTINGS, locationStep(granted = false, canAsk = false))
}
