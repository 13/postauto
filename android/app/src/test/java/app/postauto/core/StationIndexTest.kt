package app.postauto.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class StationIndexTest {
    private val index = StationIndex(StationIndex.readTsv(File("src/main/assets/stations.tsv").inputStream()))

    private fun top(q: String) = index.search(q).first()

    @Test fun bundledNamesLoad() = assertTrue(index.size > 3000)

    @Test fun exactGermanName() = assertEquals("it:22021:2401", top("Dorf Tirol, Busbahnhof").id)

    @Test fun lowercasePartial() = assertEquals("it:22021:2401", top("dorf tir bus").id)

    @Test fun italianName() = assertEquals("it:22021:2401", top("Tirolo Autostazione").id)

    @Test fun shortQueryPrefersStation() = assertEquals("it:22021:468", top("bozen bahnhof").id)

    @Test fun umlautsAndAccents() {
        assertEquals(StationIndex.normalize("Brixen Bahnhof"), StationIndex.normalize("brixen  bahnhof"))
        assertEquals("muhlanger", StationIndex.normalize("Mühlanger"))
        assertEquals("strasse", StationIndex.normalize("Straße"))
    }

    @Test fun noMatch() = assertTrue(index.search("xyzzy qwerty").isEmpty())
}
