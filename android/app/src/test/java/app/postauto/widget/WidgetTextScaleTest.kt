package app.postauto.widget

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Text in the widget stays at its base size on a big widget (a bigger widget shows more rows instead) and only
 * shrinks, down to 0.75, when the widget is too narrow or too short for it. User report 2026-12-05: a tall,
 * full-width widget showed two rows of 1.6× text.
 */
class WidgetTextScaleTest {
    @Test
    fun fullWidthTallWidgetUsesBaseSize() {
        assertEquals(1.0f, widgetTextScale(370f, 580f, compact = false, compactContentDp = 92f))
    }

    @Test
    fun wideShortWidgetUsesBaseSize() {
        assertEquals(1.0f, widgetTextScale(370f, 200f, compact = false, compactContentDp = 92f))
    }

    @Test
    fun narrowWidgetShrinks() {
        // 180 / 250 = 0.72, clamped to the floor.
        assertEquals(0.75f, widgetTextScale(180f, 300f, compact = false, compactContentDp = 92f))
    }

    @Test
    fun smallWidgetFloorIs075() {
        assertEquals(0.75f, widgetTextScale(110f, 60f, compact = true, compactContentDp = 92f))
    }

    @Test
    fun compactKeepsItsHeightLimitedScale() {
        // compactContentDp already includes the phone's font size (here 1×): (100 - 12) / 92 ≈ 0.957 < 300 / 250.
        assertEquals(minOf(1.0f, (100f - 12f) / 92f), widgetTextScale(300f, 100f, compact = true, compactContentDp = 92f))
    }

    @Test
    fun largeFontsShrinkTheCompactLayout() {
        // At 1.3× system font size the compact content is 92 × 1.3 dp tall: (100 - 12) / 119.6 ≈ 0.736 → floor.
        assertEquals(0.75f, widgetTextScale(300f, 100f, compact = true, compactContentDp = 92f * 1.3f))
    }
}
