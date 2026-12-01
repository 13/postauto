package app.postauto.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FoldTest {
    // Same results as the former java.text.Normalizer-based normalisation (marks dropped, ß → ss).
    @Test fun umlautsLoseTheirMarks() = assertEquals("muhlbach", fold("Mühlbach"))
    @Test fun italianAccents() = assertEquals("citta", fold("Città"))
    @Test fun sharpS() = assertEquals("strasse", fold("Straße"))
    @Test fun upperCase() = assertEquals("brixen", fold("BRIXEN"))
    @Test fun ladinLetters() = assertEquals("sela urtijei", fold("Sëla Urtijëi"))
    @Test fun punctuationBecomesSpace() = assertEquals("dorf tirol busbahnhof", StationIndex.normalize("Dorf Tirol, Busbahnhof"))
}
