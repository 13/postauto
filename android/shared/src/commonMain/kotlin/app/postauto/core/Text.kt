package app.postauto.core

/**
 * Lower-case and strip accents: "Città" → "citta", "Mühlbach" → "muhlbach", "Straße" → "strasse".
 * Replaces java.text.Normalizer (NFD + drop combining marks), which common Kotlin lacks; covers Latin-1 and
 * Latin Extended-A (table generated from Unicode NFD), which is all that South Tyrolean German, Italian and Ladin names use.
 */
fun fold(s: String): String {
    val sb = StringBuilder(s.length + 4)
    for (c in s.lowercase()) {
        if (c == 'ß') { sb.append("ss"); continue }
        val i = FROM.indexOf(c)
        when {
            i >= 0 -> sb.append(TO[i])
            c in '̀'..'ͯ' -> Unit // combining mark
            else -> sb.append(c)
        }
    }
    return sb.toString()
}

private const val FROM = "àáâãäåçèéêëìíîïñòóôõöùúûüýÿāăąćĉċčďēĕėęěĝğġģĥĩīĭįĵķĺļľńņňōŏőŕŗřśŝşšţťũūŭůűųŵŷźżž"
private const val TO = "aaaaaaceeeeiiiinooooouuuuyyaaaccccdeeeeegggghiiiijklllnnnooorrrssssttuuuuuuwyzzz"
