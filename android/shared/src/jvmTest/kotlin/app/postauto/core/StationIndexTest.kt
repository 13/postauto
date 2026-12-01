package app.postauto.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import okio.Buffer
import okio.buffer
import okio.source

class StationIndexTest {
    private val index = StationIndex(StationIndex.readTsv(File("src/commonMain/composeResources/files/stations.tsv").source().buffer()))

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

    @Test fun italianFirst() {
        val tsv = "station\tname_de\tname_it\tlocality_de\nit:22021:2401\tDorf Tirol, Busbahnhof\tTirolo, Autostazione\tDorf Tirol\n"
        val de = StationIndex.readTsv(Buffer().writeUtf8(tsv)).single()
        val it = StationIndex.readTsv(Buffer().writeUtf8(tsv), italianFirst = true).single()
        assertEquals("Dorf Tirol, Busbahnhof", de.name)
        assertEquals("Tirolo, Autostazione", it.name)
        assertEquals("Dorf Tirol, Busbahnhof", it.altName)
        // both languages stay searchable
        assertEquals("it:22021:2401", StationIndex(listOf(it)).search("dorf tirol").single().id)
    }
}
