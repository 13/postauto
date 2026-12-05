import groovy.json.JsonSlurper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.File

class XcStringsTest {
    private fun res(body: String) = """<?xml version="1.0" encoding="utf-8"?>
<resources>
$body
</resources>"""

    @Suppress("UNCHECKED_CAST")
    private fun catalog(vararg langs: Pair<String, String>): Map<String, Any?> =
        JsonSlurper().parseText(XcStrings.convert(mapOf(*langs).mapValues { res(it.value) })) as Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.at(vararg path: String): Any? =
        path.fold(this as Any?) { m, k -> (m as Map<String, Any?>?)?.get(k) }

    private fun Map<String, Any?>.value(key: String, lang: String) =
        at("strings", key, "localizations", lang, "stringUnit", "value")

    @Test fun plainStringInAllLanguages() {
        val c = catalog(
            "en" to """<string name="now">Now</string>""",
            "de" to """<string name="now">Jetzt</string>""",
            "it" to """<string name="now">Adesso</string>""",
        )
        assertEquals("en", c["sourceLanguage"])
        assertEquals("1.0", c["version"])
        assertEquals("Now", c.value("now", "en"))
        assertEquals("Jetzt", c.value("now", "de"))
        assertEquals("Adesso", c.value("now", "it"))
        assertEquals("translated", c.at("strings", "now", "localizations", "de", "stringUnit", "state"))
    }

    @Test fun placeholdersBecomeSwiftFormats() {
        val c = catalog("en" to """<string name="t">%1${'$'}s at %2${'$'}s, %1${'$'}d min, 50%%</string>""")
        assertEquals("%1\$@ at %2\$@, %1\$lld min, 50%%", c.value("t", "en"))
    }

    @Test fun androidEscapesAreRemoved() {
        val c = catalog("it" to """<string name="t">l\'orario \"x\" a &amp; b\nc</string>""", "en" to """<string name="t">x</string>""")
        assertEquals("l'orario \"x\" a & b\nc", c.value("t", "it"))
    }

    @Test fun pluralsBecomeVariations() {
        val c = catalog(
            "en" to """<plurals name="transfers"><item quantity="one">%1${'$'}d transfer</item><item quantity="other">%1${'$'}d transfers</item></plurals>""",
            "de" to """<plurals name="transfers"><item quantity="one">%1${'$'}d Umstieg</item><item quantity="other">%1${'$'}d Umstiege</item></plurals>""",
        )
        assertEquals("%1\$lld Umstieg", c.at("strings", "transfers", "localizations", "de", "variations", "plural", "one", "stringUnit", "value"))
        assertEquals("%1\$lld transfers", c.at("strings", "transfers", "localizations", "en", "variations", "plural", "other", "stringUnit", "value"))
    }

    /** iOS shows the key ("app_name") when the phone's language lacks it, so every language gets the source text. */
    @Test fun untranslatableInEveryLanguage() {
        val c = catalog(
            "en" to """<string name="app_name" translatable="false">postauto</string>""",
            "de" to """<string name="app_name">ignored</string>""",
        )
        assertEquals(false, c.at("strings", "app_name", "shouldTranslate"))
        assertEquals("postauto", c.value("app_name", "en"))
        assertEquals("postauto", c.value("app_name", "de"))
    }

    @Test fun missingTranslationFallsBackToSource() {
        val c = catalog("en" to """<string name="a">A</string>""", "de" to "")
        assertEquals("A", c.value("a", "de"))
        assertFalse((c.at("strings", "a") as Map<*, *>).containsKey("shouldTranslate"))
    }

    /** Keys are looked up through a variable, so Xcode cannot find them in code; "manual" stops it marking them stale. */
    @Test fun keysAreMarkedManual() {
        val c = catalog("en" to """<string name="a">A</string>""")
        assertEquals("manual", c.at("strings", "a", "extractionState"))
    }

    @Test fun quotedStringsKeepTheirSpacesAndLoseTheQuotes() {
        val c = catalog("en" to """<string name="q">"  two  spaces "</string><string name="w">a   b
            c</string>""")
        assertEquals("  two  spaces ", c.value("q", "en"))
        assertEquals("a b c", c.value("w", "en"))
    }

    @Test fun unicodeEscapes() {
        val c = catalog("en" to """<string name="u">Wait\u2026 \u00e8</string>""")
        assertEquals("Wait\u2026 \u00e8", c.value("u", "en"))
    }

    @Test fun literalPercentBeforeLetterStaysLiteral() {
        val c = catalog("en" to """<string name="p">100%%s and %1${'$'}s</string>""")
        assertEquals("100%%s and %1\$@", c.value("p", "en"))
    }

    /** System texts (the location prompt) for InfoPlist.xcstrings, from named strings of the same source. */
    @Test fun infoPlistKeysTakeTheirTextFromNamedStrings() {
        @Suppress("UNCHECKED_CAST")
        val c = JsonSlurper().parseText(XcStrings.infoPlist(
            mapOf("en" to res("""<string name="location_reason">Shows stops near you.</string>"""),
                  "de" to res("""<string name="location_reason">Zeigt Haltestellen in deiner Nähe.</string>""")),
            mapOf("NSLocationWhenInUseUsageDescription" to "location_reason"),
        )) as Map<String, Any?>
        assertEquals("Zeigt Haltestellen in deiner Nähe.", c.value("NSLocationWhenInUseUsageDescription", "de"))
        assertEquals("Shows stops near you.", c.value("NSLocationWhenInUseUsageDescription", "en"))
        assertNull(c.at("strings", "location_reason"))
    }

    /** The committed catalog must follow shared/strings (run :shared:generateIosStrings after editing the XML). */
    @Test fun committedCatalogMatchesTheStrings() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "shared/strings").isDirectory }
        val langs = mapOf("en" to "values", "de" to "values-de", "it" to "values-it")
            .mapValues { (_, dir) -> File(root, "shared/strings/$dir/strings.xml").readText() }
        assertEquals(XcStrings.convert(langs), File(root, "iosApp/iosApp/Localizable.xcstrings").readText(),
            "Localizable.xcstrings is out of date: run ./gradlew :shared:generateIosStrings")
        assertEquals(XcStrings.infoPlist(langs, XcStrings.INFO_PLIST_KEYS), File(root, "iosApp/iosApp/InfoPlist.xcstrings").readText(),
            "InfoPlist.xcstrings is out of date: run ./gradlew :shared:generateIosStrings")
    }
}
