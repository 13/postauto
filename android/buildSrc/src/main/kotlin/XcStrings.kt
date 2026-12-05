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
            // Every language gets an entry: iOS does not fall back to the source language for a single missing key
            // (it shows the key, e.g. "app_name"), unlike Android. Untranslatable or not yet translated → source text.
            val source = parsed[sourceLanguage]?.get(key)
            val locs = parsed.keys.sorted()
                .mapNotNull { lang ->
                    val own = if (key in untranslatable) null else parsed.getValue(lang)[key]
                    (own ?: source)?.let { lang to localization(it.first) }
                }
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

    /** Info.plist keys (system prompts) → the string in shared/strings that holds their text. */
    val INFO_PLIST_KEYS = mapOf(
        "NSLocationWhenInUseUsageDescription" to "location_reason",
        "NSCalendarsWriteOnlyAccessUsageDescription" to "calendar_reason",
    )

    /** InfoPlist.xcstrings: each Info.plist key with the translations of its named string. */
    fun infoPlist(sources: Map<String, String>, keys: Map<String, String>, sourceLanguage: String = "en"): String {
        val parsed = sources.mapValues { parse(it.value) }
        val strings = keys.toSortedMap().mapValues { (_, name) ->
            val locs = parsed.keys.sorted()
                .mapNotNull { lang -> parsed.getValue(lang)[name]?.let { lang to localization(it.first) } }
                .toMap()
            mapOf("extractionState" to "manual", "localizations" to locs)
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

    /** `%%` (a literal percent) is matched first so the `%s` inside `%%s` is not taken for a placeholder. */
    private val format = Regex("""%%|%(\d+\$)?([sd])""")

    /** Android resource text rules: `"…"` keeps whitespace literally, other whitespace runs collapse, `\` escapes. */
    private fun convertText(raw: String): String {
        val chars = ArrayList<Pair<Char, Boolean>>() // (char, literal)
        var quoted = false
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                c == '\\' && i + 1 < raw.length -> {
                    val n = raw[i + 1]
                    if (n == 'u' && i + 6 <= raw.length) {
                        chars += raw.substring(i + 2, i + 6).toInt(16).toChar() to true
                        i += 6
                        continue
                    }
                    chars += when (n) {
                        'n' -> '\n'
                        't' -> '\t'
                        else -> n // \' \" \\ \@ \?
                    } to true
                    i += 2
                    continue
                }
                c == '"' -> quoted = !quoted
                c.isWhitespace() && !quoted -> if (chars.lastOrNull()?.let { it.first == ' ' && !it.second } != true) chars += ' ' to false
                else -> chars += c to quoted
            }
            i++
        }
        while (chars.firstOrNull()?.let { it.first == ' ' && !it.second } == true) chars.removeAt(0)
        while (chars.lastOrNull()?.let { it.first == ' ' && !it.second } == true) chars.removeAt(chars.size - 1)
        val text = chars.joinToString("") { it.first.toString() }
        return format.replace(text) { m ->
            if (m.value == "%%") "%%" else "%" + m.groupValues[1] + if (m.groupValues[2] == "s") "@" else "lld"
        }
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
