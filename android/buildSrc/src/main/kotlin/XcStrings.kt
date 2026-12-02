import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Android `strings.xml` (the single text source in shared/strings) → Apple String Catalog (`.xcstrings`) JSON.
 * Handles `<string>`, `<plurals>`, `translatable="false"`, Android escapes and `%1$s` / `%1$d` placeholders.
 */
object XcStrings {
    private sealed interface Entry
    private data class Text(val value: String) : Entry
    private data class Plural(val forms: Map<String, String>) : Entry

    /** [sources]: language code → strings.xml text. Returns the catalog JSON (keys sorted). */
    fun convert(sources: Map<String, String>, sourceLanguage: String = "en"): String {
        val parsed = sources.mapValues { parse(it.value) }
        val untranslatable = parsed[sourceLanguage].orEmpty().filterValues { it.second }.keys
        val keys = parsed.values.flatMap { it.keys }.toSortedSet()
        val strings = keys.associateWith { key ->
            val locs = parsed.keys.sorted()
                .filter { lang -> key !in untranslatable || lang == sourceLanguage }
                .mapNotNull { lang -> parsed.getValue(lang)[key]?.let { lang to localization(it.first) } }
                .toMap()
            buildMap<String, Any> {
                // Looked up through a variable key in Swift: Xcode cannot see the use, "manual" keeps it from going stale.
                put("extractionState", "manual")
                put("localizations", locs)
                if (key in untranslatable) put("shouldTranslate", false)
            }
        }
        return json(mapOf("sourceLanguage" to sourceLanguage, "strings" to strings, "version" to "1.0"), 0) + "\n"
    }

    private fun localization(e: Entry): Map<String, Any> = when (e) {
        is Text -> unit(e.value)
        is Plural -> mapOf("variations" to mapOf("plural" to e.forms.toSortedMap().mapValues { unit(it.value) }))
    }

    private fun unit(v: String) = mapOf("stringUnit" to mapOf("state" to "translated", "value" to v))

    /** name → (entry, untranslatable). */
    private fun parse(xml: String): Map<String, Pair<Entry, Boolean>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream())
        val out = linkedMapOf<String, Pair<Entry, Boolean>>()
        val nodes = doc.documentElement.childNodes
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            val name = el.getAttribute("name")
            val fixed = el.getAttribute("translatable") == "false"
            when (el.tagName) {
                "string" -> out[name] = Text(convertText(el.textContent)) to fixed
                "plurals" -> {
                    val items = el.getElementsByTagName("item")
                    val forms = (0 until items.length).associate { j ->
                        val item = items.item(j) as Element
                        item.getAttribute("quantity") to convertText(item.textContent)
                    }
                    out[name] = Plural(forms) to fixed
                }
            }
        }
        return out
    }

    private val format = Regex("""%(\d+\$)?([sd])""")

    private fun convertText(raw: String): String {
        val unescaped = buildString {
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c == '\\' && i + 1 < raw.length) {
                    when (val n = raw[i + 1]) {
                        'n' -> append('\n')
                        't' -> append('\t')
                        else -> append(n) // \' \" \\ \@ \?
                    }
                    i += 2
                } else {
                    append(c)
                    i++
                }
            }
        }
        return format.replace(unescaped) { m -> "%" + m.groupValues[1] + if (m.groupValues[2] == "s") "@" else "lld" }
    }

    private fun json(v: Any?, indent: Int): String {
        val pad = "  ".repeat(indent + 1)
        val end = "  ".repeat(indent)
        return when (v) {
            is Map<*, *> -> if (v.isEmpty()) "{}" else v.entries.joinToString(",\n", "{\n", "\n$end}") { (k, x) ->
                pad + quote(k.toString()) + " : " + json(x, indent + 1)
            }
            is String -> quote(v)
            is Boolean -> v.toString()
            else -> error("unsupported $v")
        }
    }

    private fun quote(s: String) = buildString {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }
}
