package app.postauto.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import okio.Buffer
import okio.buffer
import okio.source

class StationIndexTest {
    private val index = StationIndex(StationIndex.readTsv(File("bundled/stations.tsv").source().buffer()))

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

    // ---------------------------------------------------------------- typos

    @Test fun typoFindsBrixen() = assertTrue(top("brixem").name.startsWith("Brixen"))

    @Test fun typoFindsMeran() = assertTrue(top("meram").name.startsWith("Meran"))

    @Test fun typoSwapAndPrefix() {
        assertTrue(top("brxien bahnhof").name.startsWith("Brixen"))
        assertTrue(top("kastlru").name.startsWith("Kastelruth"))
    }

    @Test fun realPrefixStaysPrefix() = assertTrue(top("bolzan").altName.startsWith("Bolzano"))

    @Test fun shortWordsNoTypo() {
        val idx = StationIndex(listOf(Station("a", "Bozen, Bahnhof"), Station("b", "Lana, Gries")))
        assertTrue(idx.search("bozn").isEmpty())
        assertTrue(idx.search("lanx").isEmpty())
    }

    @Test fun typoNeverBeatsRealMatch() {
        // "Plars" is one edit from "plaus", short and a favourite; a mere contains hit still wins.
        val idx = StationIndex(listOf(Station("typo", "Plars"), Station("real", "Algund, Oberplausweg")))
        assertEquals(listOf("real", "typo"), idx.search("plaus", preferred = setOf("typo")).map { it.id })
    }

    @Test fun editDistance() {
        fun d1(a: String, b: String) = StationIndex.within1(a, a.length, b, b.length)
        assertTrue(d1("brixen", "brixen"))
        assertTrue(d1("brixem", "brixen"))
        assertTrue(d1("brxien", "brixen"))
        assertTrue(d1("brixn", "brixen"))
        assertTrue(d1("brrixen", "brixen"))
        assertTrue(!d1("brxin", "brixen"))
        assertTrue(!d1("bixem", "brixen"))
        assertTrue(StationIndex.prefixWithin1("kastlru", "kastelruth"))
        assertTrue(!StationIndex.prefixWithin1("kastlx", "kastelruth"))
    }

    @Test fun searchIsFast() {
        val queries = listOf("brixem", "meram", "bozen bahnhof", "dorf tir bus", "kastlru", "xyzzy qwerty", "st ulrich", "urtijei", "bahnhfo")
        repeat(3) { queries.forEach { index.search(it) } } // warm-up
        val start = System.nanoTime()
        val n = 20
        repeat(n) { queries.forEach { index.search(it) } }
        val perQueryMs = (System.nanoTime() - start) / 1e6 / (n * queries.size)
        println("StationIndex: %.2f ms per query over %d stations".format(perQueryMs, index.size))
        assertTrue(perQueryMs < 50, "search took $perQueryMs ms per query")
    }

    // ---------------------------------------------------------------- favourites and recents first

    @Test fun preferredFirstAmongEqualMatches() {
        val plain = index.search("brixen").take(3).map { it.id }
        val fav = index.search("brixen").first { it.id !in plain }
        val ranked = index.search("brixen", preferred = setOf(fav.id))
        assertEquals(fav.id, ranked.first().id)
    }

    @Test fun preferredDoesNotBeatBetterMatch() {
        val idx = StationIndex(listOf(Station("a", "Bozen, Bahnhof"), Station("b", "Bozen, Busbahnhof")))
        assertEquals(listOf("a", "b"), idx.search("bozen bahnhof", preferred = setOf("b")).map { it.id })
        assertEquals(listOf("b", "a"), idx.search("bozen", preferred = setOf("b")).map { it.id })
    }

    // ---------------------------------------------------------------- Ladin aliases

    @Test fun ladinUrtijei() {
        val hits = index.search("urtijei")
        assertTrue(hits.size >= 10)
        assertTrue(hits.all { it.locality == "St. Ulrich" }, hits.map { it.name }.toString())
        assertEquals(hits, index.search("Urtijëi"))
    }

    @Test fun ladinSelva() {
        // "Selva dei Molini" (Mühlwald) matches as well, but the shorter Ladin names go first.
        val hits = index.search("sëlva", limit = 100)
        assertTrue(hits.first().locality.startsWith("Wolkenstein"), hits.first().name)
        assertTrue(hits.any { it.locality == "Plan de Gralba (Wolkenstein in Gröden)" })
    }

    @Test fun ladinWithStreetAndSubPlace() {
        assertEquals("Stern (Abtei)", top("la ila").locality)
        assertEquals("St. Vigil (Enneberg)", top("al plan").locality)
        assertEquals("Kolfuschg (Corvara)", top("calfosch").locality)
        assertTrue(top("san ciascian").name.startsWith("St. Kassian"))
        // displayed names stay German
        assertTrue(index.search("urtijei").none { "Urtij" in it.name })
    }

    @Test fun ladinTargetsExist() {
        // Every key is a real locality of stations.tsv, or the place/municipality part of one ("X (Y)").
        val localities = StationIndex.readTsv(File("bundled/stations.tsv").source().buffer()).map { it.locality }.toSet()
        val parts = localities.flatMap { listOf(it) + (Regex("""^(.*) \((.*)\)$""").matchEntire(it)?.groupValues?.drop(1) ?: emptyList()) }.toSet()
        for (german in StationIndex.LADIN.keys) assertTrue(german in parts, german)
    }

    @Test fun ladinInItalianUi() {
        val tsv = "station\tname_de\tname_it\tlocality_de\nx\tSt. Ulrich, Scholer\tOrtisei, Scholer\tSt. Ulrich\n"
        val st = StationIndex.readTsv(Buffer().writeUtf8(tsv), italianFirst = true)
        assertEquals("x", StationIndex(st).search("urtijei scholer").single().id)
    }
}
