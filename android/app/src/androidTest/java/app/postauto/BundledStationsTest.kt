package app.postauto

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.postauto.data.AndroidPlatform
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The bundled stop names (search, nearby) must load from wherever the build packs them. */
@RunWith(AndroidJUnit4::class)
class BundledStationsTest {
    @Test fun bundledStationsAreReadable() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val line = AndroidPlatform(ctx).bundledStations().use { it.readUtf8Line() }
        assertNotNull(line)
        assertEquals(4, line.split('\t').size, line)
    }
}
