package app.postauto.core

import app.postauto.ui.formatDistance
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FormatDistanceTest {
    @Test fun metresBelowOneKilometre() = assertEquals("234 m", formatDistance(234, ","))
    @Test fun kilometresRoundToTenths() = assertEquals("1,5 km", formatDistance(1460, ","))
    @Test fun englishSeparator() = assertEquals("2.0 km", formatDistance(1999, "."))
}
