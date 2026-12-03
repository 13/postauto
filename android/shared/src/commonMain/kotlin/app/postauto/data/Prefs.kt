package app.postauto.data

import app.postauto.core.*
import com.russhwolf.settings.Settings
import app.postauto.core.Station
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Light/dark appearance; SYSTEM follows the phone. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Language of stop names (Bozen / Bolzano); AUTO = Italian for an Italian UI, else German. */
enum class StopNames { AUTO, GERMAN, ITALIAN }

/** A saved stop (to == null) or a saved route from → to. */
data class Favorite(val from: Station, val to: Station?) {
    val key get() = from.id + "|" + (to?.id ?: "")
}

/** Small persisted state: favorites, recent stations, last search, settings. */
class Prefs(private val sp: Settings) {

    private val _favorites = MutableStateFlow(readFavorites())
    val favorites: StateFlow<List<Favorite>> = _favorites.asStateFlow()

    private val _recents = MutableStateFlow(readStations("recents"))
    val recents: StateFlow<List<Station>> = _recents.asStateFlow()

    private val _wifiOnly = MutableStateFlow(sp.getBoolean("wifi_only", true))
    val wifiOnly: StateFlow<Boolean> = _wifiOnly.asStateFlow()

    private val _theme = MutableStateFlow(enumPref("theme", ThemeMode.SYSTEM))
    val theme: StateFlow<ThemeMode> = _theme.asStateFlow()

    /** Android 12+: colours from the wallpaper. */
    private val _dynamicColor = MutableStateFlow(sp.getBoolean("dynamic_color", true))
    val dynamicColor: StateFlow<Boolean> = _dynamicColor.asStateFlow()

    private val _stopNames = MutableStateFlow(enumPref("stop_names", StopNames.AUTO))
    val stopNames: StateFlow<StopNames> = _stopNames.asStateFlow()

    private val _reminderLead = MutableStateFlow(sp.getInt("reminder_lead", REMINDER_LEAD_DEFAULT).takeIf { it in REMINDER_LEADS } ?: REMINDER_LEAD_DEFAULT)
    /** Minutes before departure a new reminder fires; one of [REMINDER_LEADS]. */
    val reminderLead: StateFlow<Int> = _reminderLead.asStateFlow()

    var lastSearch: Favorite?
        get() = sp.getStringOrNull("last")?.let { runCatching { favFrom(Json.parseToJsonElement(it).jsonObject) }.getOrNull() }
        set(v) {
            if (v == null) sp.remove("last") else sp.putString("last", favJson(v).toString())
        }

    fun isFavorite(from: Station?, to: Station?) =
        from != null && _favorites.value.any { it.from.id == from.id && it.to?.id == to?.id }

    fun toggleFavorite(from: Station, to: Station?) {
        val f = Favorite(from, to)
        val list = _favorites.value
        val next = if (list.any { it.key == f.key }) list.filterNot { it.key == f.key } else list + f
        _favorites.value = next
        sp.putString("favorites", JsonArray(next.map(::favJson)).toString())
    }

    fun removeFavorite(f: Favorite) {
        if (_favorites.value.any { it.key == f.key }) toggleFavorite(f.from, f.to)
    }

    fun addRecent(s: Station) {
        val next = (listOf(s) + _recents.value.filterNot { it.id == s.id }).take(8)
        _recents.value = next
        sp.putString("recents", JsonArray(next.map(::stationJson)).toString())
    }

    fun setWifiOnly(v: Boolean) {
        _wifiOnly.value = v
        sp.putBoolean("wifi_only", v)
    }

    /** Saved favorites and recents keep the names they were saved with; [lookup] gives the current ones. */
    fun renameStations(lookup: (String) -> Station?) {
        fun Station.renamed() = lookup(id)?.let { copy(name = it.name, altName = it.altName) } ?: this
        val favs = _favorites.value.map { Favorite(it.from.renamed(), it.to?.renamed()) }
        if (favs != _favorites.value) {
            _favorites.value = favs
            sp.putString("favorites", JsonArray(favs.map(::favJson)).toString())
        }
        val rec = _recents.value.map { it.renamed() }
        if (rec != _recents.value) {
            _recents.value = rec
            sp.putString("recents", JsonArray(rec.map(::stationJson)).toString())
        }
        lastSearch?.let { l -> lastSearch = Favorite(l.from.renamed(), l.to?.renamed()) }
    }

    fun clearRecents() {
        _recents.value = emptyList()
        sp.remove("recents")
    }

    fun setTheme(v: ThemeMode) {
        _theme.value = v
        sp.putString("theme", v.name)
    }

    fun setDynamicColor(v: Boolean) {
        _dynamicColor.value = v
        sp.putBoolean("dynamic_color", v)
    }

    fun setStopNames(v: StopNames) {
        _stopNames.value = v
        sp.putString("stop_names", v.name)
    }

    fun setReminderLead(minutes: Int) {
        require(minutes in REMINDER_LEADS) { "unsupported lead $minutes" }
        _reminderLead.value = minutes
        sp.putInt("reminder_lead", minutes)
    }

    /** "de" or "it": the language stop names are shown in, given the UI language [ui]. */
    fun stopNameLanguage(ui: String): String = when (_stopNames.value) {
        StopNames.GERMAN -> "de"
        StopNames.ITALIAN -> "it"
        StopNames.AUTO -> if (ui == "it") "it" else "de"
    }

    private inline fun <reified E : Enum<E>> enumPref(key: String, default: E): E =
        sp.getStringOrNull(key)?.let { v -> enumValues<E>().firstOrNull { it.name == v } } ?: default

    private fun stationJson(s: Station) = JsonObject(
        mapOf("id" to JsonPrimitive(s.id), "name" to JsonPrimitive(s.name), "alt" to JsonPrimitive(s.altName), "loc" to JsonPrimitive(s.locality)),
    )

    private fun stationFrom(o: JsonObject) = Station(
        (o["id"] ?: error("station without id")).jsonPrimitive.content,
        o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        o["alt"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        o["loc"]?.jsonPrimitive?.contentOrNull.orEmpty(),
    )

    private fun favJson(f: Favorite) = JsonObject(mapOf("from" to stationJson(f.from), "to" to (f.to?.let(::stationJson) ?: JsonNull)))

    private fun favFrom(o: JsonObject) = Favorite(
        stationFrom((o["from"] ?: error("favourite without from")).jsonObject),
        (o["to"] as? JsonObject)?.let(::stationFrom),
    )

    private fun readFavorites(): List<Favorite> = runCatching {
        Json.parseToJsonElement(sp.getString("favorites", "[]")).jsonArray.mapNotNull { runCatching { favFrom(it.jsonObject) }.getOrNull() }
    }.getOrDefault(emptyList())

    private fun readStations(key: String): List<Station> = runCatching {
        Json.parseToJsonElement(sp.getString(key, "[]")).jsonArray.mapNotNull { runCatching { stationFrom(it.jsonObject) }.getOrNull() }
    }.getOrDefault(emptyList())

    companion object {
        val REMINDER_LEADS = listOf(2, 5, 10, 15)
        const val REMINDER_LEAD_DEFAULT = 5
    }
}
